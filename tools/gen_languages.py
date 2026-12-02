#!/usr/bin/env python3
"""Single source of truth for EasyTalk's languages.

Generates:
  static/languages.js                     (web page)
  server/languages.json                   (Python server)
  ios/EasyTalk/LanguageCatalog.swift      (iPhone app)
  android/app/src/main/assets/languages.json (Android app)

Run after editing:  python3 tools/gen_languages.py
Soniox's real-time model and its read-aloud cover the same 60 languages
(https://soniox.com/docs/stt/concepts/supported-languages). Cantonese has no
code of its own: Soniox hears it with the Chinese ("zh") model and has no
Cantonese voice, so EasyTalk uses the device's Hong Kong voice for it.
"""
import json
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]

# code, Chinese name, English name — every language Soniox supports.
SONIOX = """
af 南非荷兰语 Afrikaans
sq 阿尔巴尼亚语 Albanian
ar 阿拉伯语 Arabic
az 阿塞拜疆语 Azerbaijani
eu 巴斯克语 Basque
be 白俄罗斯语 Belarusian
bn 孟加拉语 Bengali
bs 波斯尼亚语 Bosnian
bg 保加利亚语 Bulgarian
ca 加泰罗尼亚语 Catalan
zh 普通话 Chinese
hr 克罗地亚语 Croatian
cs 捷克语 Czech
da 丹麦语 Danish
nl 荷兰语 Dutch
en 英语 English
et 爱沙尼亚语 Estonian
fi 芬兰语 Finnish
fr 法语 French
gl 加利西亚语 Galician
de 德语 German
el 希腊语 Greek
gu 古吉拉特语 Gujarati
he 希伯来语 Hebrew
hi 印地语 Hindi
hu 匈牙利语 Hungarian
id 印尼语 Indonesian
it 意大利语 Italian
ja 日语 Japanese
kn 卡纳达语 Kannada
kk 哈萨克语 Kazakh
ko 韩语 Korean
lv 拉脱维亚语 Latvian
lt 立陶宛语 Lithuanian
mk 马其顿语 Macedonian
ms 马来语 Malay
ml 马拉雅拉姆语 Malayalam
mr 马拉地语 Marathi
no 挪威语 Norwegian
fa 波斯语 Persian
pl 波兰语 Polish
pt 葡萄牙语 Portuguese
pa 旁遮普语 Punjabi
ro 罗马尼亚语 Romanian
ru 俄语 Russian
sr 塞尔维亚语 Serbian
sk 斯洛伐克语 Slovak
sl 斯洛文尼亚语 Slovenian
es 西班牙语 Spanish
sw 斯瓦希里语 Swahili
sv 瑞典语 Swedish
tl 他加禄语 Tagalog
ta 泰米尔语 Tamil
te 泰卢固语 Telugu
th 泰语 Thai
tr 土耳其语 Turkish
uk 乌克兰语 Ukrainian
ur 乌尔都语 Urdu
vi 越南语 Vietnamese
cy 威尔士语 Welsh
"""

# Shown first in pickers; also the languages switched on by default.
FEATURED = ["zh", "yue", "en", "fr", "es", "ja", "ko", "fa", "vi"]
DEFAULT_ENABLED = FEATURED

PROMPT_NAMES = {
    "zh": "Simplified Chinese (Mandarin)",
    "yue": "Cantonese (Hong Kong style, written in Traditional Chinese characters)",
    "en": "Canadian English",
    "fr": "Canadian French",
    "es": "Spanish (Latin American)",
    "fa": "Persian (Farsi, as spoken in Iran)",
    "tl": "Tagalog (Filipino)",
    "no": "Norwegian (Bokmål)",
    "sr": "Serbian (Latin script)",
    "bs": "Bosnian (Latin script)",
    "kk": "Kazakh (Cyrillic script)",
}

SPEECH = {
    "zh": "zh-CN", "yue": "zh-HK", "en": "en-CA", "fr": "fr-CA", "es": "es-MX", "pt": "pt-BR",
    "ja": "ja-JP", "ko": "ko-KR", "fa": "fa-IR", "vi": "vi-VN", "de": "de-DE", "it": "it-IT",
    "ru": "ru-RU", "ar": "ar-SA", "hi": "hi-IN", "nl": "nl-NL", "pl": "pl-PL", "tr": "tr-TR",
    "uk": "uk-UA", "th": "th-TH", "id": "id-ID", "ms": "ms-MY", "he": "he-IL", "el": "el-GR",
    "sv": "sv-SE", "da": "da-DK", "no": "nb-NO", "fi": "fi-FI", "cs": "cs-CZ", "sk": "sk-SK",
    "hu": "hu-HU", "ro": "ro-RO", "bg": "bg-BG", "hr": "hr-HR", "ca": "ca-ES", "ta": "ta-IN",
    "te": "te-IN", "tl": "fil-PH",
}

NO_SPACES = {"zh", "yue", "ja", "th"}
RTL = {"ar", "fa", "he", "ur"}

# Hand-written quick phrases: (button label in that language, what to say in it).
# Other languages get theirs from ChatGPT the first time they are used.
PHRASES = {
    "zh": [("请再说一遍", "不好意思，能再说一遍吗？"), ("请说慢一点", "能说慢一点吗？"),
           ("让我想一下", "让我想一下。"), ("说简单一点", "不好意思，我的中文不太好，能说简单一点吗？"),
           ("能写下来吗", "能帮我写下来吗？"), ("我明白了", "好的，我明白了，谢谢。")],
    "yue": [("再講一次", "唔好意思，可唔可以再講一次？"), ("講慢啲", "可唔可以講慢少少？"),
            ("等我諗吓", "等我諗一諗先。"), ("講簡單啲", "唔好意思，我廣東話唔係好好，可唔可以講簡單啲？"),
            ("寫低佢", "可唔可以幫我寫低？"), ("我明白", "好，我明白喇，唔該晒。")],
    "en": [("Say again", "Sorry, could you say that again?"), ("Slower", "Could you speak a little slower, please?"),
           ("Let me think", "Let me think for a second."),
           ("Simpler", "Sorry, my English isn't great. Could you say it more simply?"),
           ("Write it down", "Could you write that down for me, please?"), ("I understand", "Okay, I understand. Thank you.")],
    "fr": [("Répéter", "Pardon, pouvez-vous répéter, s'il vous plaît ?"),
           ("Plus lentement", "Pourriez-vous parler un peu plus lentement, s'il vous plaît ?"),
           ("Je réfléchis", "Laissez-moi réfléchir une seconde."),
           ("Plus simple", "Désolé, mon français n'est pas très bon. Pourriez-vous le dire plus simplement ?"),
           ("Par écrit", "Pourriez-vous me l'écrire, s'il vous plaît ?"), ("Je comprends", "D'accord, je comprends. Merci.")],
    "es": [("Repetir", "Perdón, ¿puede repetirlo, por favor?"), ("Más despacio", "¿Puede hablar un poco más despacio, por favor?"),
           ("Déjeme pensar", "Déjeme pensar un momento."),
           ("Más simple", "Perdón, mi español no es muy bueno. ¿Puede decirlo de forma más simple?"),
           ("Por escrito", "¿Me lo puede escribir, por favor?"), ("Entendido", "De acuerdo, entiendo. Gracias.")],
    "ja": [("もう一度", "すみません、もう一度言っていただけますか？"), ("ゆっくり", "もう少しゆっくり話していただけますか？"),
           ("考えます", "少し考えさせてください。"),
           ("簡単に", "すみません、日本語があまり得意ではないので、もう少し簡単に言っていただけますか？"),
           ("書いて", "書いていただけますか？"), ("わかりました", "わかりました。ありがとうございます。")],
    "ko": [("다시 한 번", "죄송한데, 다시 한 번 말씀해 주시겠어요?"), ("천천히", "조금 천천히 말씀해 주시겠어요?"),
           ("잠깐만요", "잠깐 생각 좀 해 볼게요."), ("쉽게", "죄송해요, 한국어를 잘 못해서요. 좀 더 쉽게 말씀해 주시겠어요?"),
           ("써 주세요", "적어 주실 수 있나요?"), ("알겠습니다", "네, 알겠습니다. 감사합니다.")],
    "fa": [("تکرار", "ببخشید، میشه دوباره بگید؟"), ("آهسته‌تر", "میشه یه کم آهسته‌تر صحبت کنید؟"),
           ("فکر کنم", "یه لحظه بذارید فکر کنم."), ("ساده‌تر", "ببخشید، فارسیم خیلی خوب نیست. میشه ساده‌تر بگید؟"),
           ("بنویسید", "میشه لطفاً برام بنویسیدش؟"), ("فهمیدم", "باشه، فهمیدم. ممنون.")],
    "vi": [("Nói lại", "Xin lỗi, bạn có thể nói lại được không?"), ("Chậm hơn", "Bạn có thể nói chậm hơn một chút được không?"),
           ("Để tôi nghĩ", "Để tôi nghĩ một chút."),
           ("Đơn giản hơn", "Xin lỗi, tiếng Việt của tôi chưa tốt. Bạn có thể nói đơn giản hơn được không?"),
           ("Viết ra", "Bạn có thể viết ra giúp tôi được không?"), ("Tôi hiểu rồi", "Vâng, tôi hiểu rồi. Cảm ơn bạn.")],
}


def build() -> list[dict]:
    rows = {}
    for line in SONIOX.strip().splitlines():
        code, zh, en = line.split(" ", 2)
        rows[code] = {"code": code, "zh": zh, "en": en}
    rows["yue"] = {"code": "yue", "zh": "粤语", "en": "Cantonese"}
    order = FEATURED + sorted((c for c in rows if c not in FEATURED), key=lambda c: rows[c]["en"])
    out = []
    for code in order:
        r = rows[code]
        out.append({
            "code": code,
            "zh": r["zh"],
            "en": r["en"],
            "prompt": PROMPT_NAMES.get(code, r["en"]),
            "speech": SPEECH.get(code, code),
            "soniox": "zh" if code == "yue" else code,
            "voice": code != "yue",
            "nospace": code in NO_SPACES,
            "rtl": code in RTL,
            "phrases": [list(p) for p in PHRASES.get(code, [])],
        })
    return out


def swift_str(s: str) -> str:
    return json.dumps(s, ensure_ascii=False)


def main() -> None:
    langs = build()
    assert all(len(l["phrases"]) in (0, 6) for l in langs)
    data = {"languages": langs, "default_enabled": DEFAULT_ENABLED}

    (ROOT / "server" / "languages.json").write_text(
        json.dumps(data, ensure_ascii=False, indent=1) + "\n", encoding="utf-8")

    android_asset = ROOT / "android" / "app" / "src" / "main" / "assets" / "languages.json"
    android_asset.parent.mkdir(parents=True, exist_ok=True)
    android_asset.write_text(json.dumps(data, ensure_ascii=False, indent=1) + "\n", encoding="utf-8")

    (ROOT / "static" / "languages.js").write_text(
        "// Generated by tools/gen_languages.py — do not edit by hand.\n"
        f"var LANGUAGES = {json.dumps(data, ensure_ascii=False)};\n"
        "if (typeof module !== 'undefined') module.exports = LANGUAGES;\n", encoding="utf-8")

    lines = [
        "// Generated by tools/gen_languages.py — do not edit by hand.",
        "",
        "struct LangInfo {",
        "    let code: String",
        "    let zh: String",
        "    let en: String",
        "    let prompt: String",
        "    let speech: String",
        "    let soniox: String",
        "    let voice: Bool",
        "    let noSpaces: Bool",
        "    let phrases: [[String]]",
        "}",
        "",
        "let defaultEnabledLanguages: [String] = [" + ", ".join(swift_str(c) for c in DEFAULT_ENABLED) + "]",
        "",
        "let languageCatalog: [LangInfo] = [",
    ]
    for l in langs:
        phrases = "[" + ", ".join("[" + swift_str(a) + ", " + swift_str(b) + "]" for a, b in l["phrases"]) + "]"
        lines.append(
            f"    LangInfo(code: {swift_str(l['code'])}, zh: {swift_str(l['zh'])}, en: {swift_str(l['en'])}, "
            f"prompt: {swift_str(l['prompt'])}, speech: {swift_str(l['speech'])}, soniox: {swift_str(l['soniox'])}, "
            f"voice: {'true' if l['voice'] else 'false'}, noSpaces: {'true' if l['nospace'] else 'false'},\n"
            f"             phrases: {phrases}),")
    lines.append("]")
    (ROOT / "ios" / "EasyTalk" / "LanguageCatalog.swift").write_text("\n".join(lines) + "\n", encoding="utf-8")
    print(f"{len(langs)} languages written")


if __name__ == "__main__":
    main()
