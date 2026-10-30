import Foundation

/// Languages EasyTalk can listen to, translate and speak.
enum Lang: String, CaseIterable, Identifiable {
    case zh, yue, en, fr, ja, ko

    var id: String { rawValue }

    /// Name shown in the (Chinese) interface.
    var title: String {
        switch self {
        case .zh: return "普通话"
        case .yue: return "粤语"
        case .en: return "英语"
        case .fr: return "法语"
        case .ja: return "日语"
        case .ko: return "韩语"
        }
    }

    /// Name used in ChatGPT prompts.
    var promptName: String {
        switch self {
        case .zh: return "Simplified Chinese (Mandarin)"
        case .yue: return "Cantonese (Hong Kong style, written in Traditional Chinese characters)"
        case .en: return "Canadian English"
        case .fr: return "Canadian French"
        case .ja: return "Japanese"
        case .ko: return "Korean"
        }
    }

    /// Soniox has no separate Cantonese code: its Chinese model hears Cantonese too.
    var sonioxCode: String { self == .yue ? "zh" : rawValue }

    /// Soniox read-aloud has no Cantonese voice; the iPhone's Hong Kong voice is used instead.
    var sonioxVoice: Bool { self != .yue }

    /// Voice for the iPhone's built-in speech.
    var speechCode: String {
        switch self {
        case .zh: return "zh-CN"
        case .yue: return "zh-HK"
        case .en: return "en-CA"
        case .fr: return "fr-CA"
        case .ja: return "ja-JP"
        case .ko: return "ko-KR"
        }
    }

    /// Written without spaces between words.
    var noSpaces: Bool { self == .zh || self == .yue || self == .ja }

    /// Two languages can be paired only if Soniox can tell them apart.
    func canPair(with other: Lang) -> Bool { sonioxCode != other.sonioxCode }
}

enum LangPrefs {
    static let mineKey = "myLang", theirsKey = "theirLang"

    static var mine: Lang { Lang(rawValue: UserDefaults.standard.string(forKey: mineKey) ?? "") ?? .zh }

    static var theirs: Lang {
        let t = Lang(rawValue: UserDefaults.standard.string(forKey: theirsKey) ?? "") ?? .en
        if t.canPair(with: mine) { return t }
        return mine == .en ? .zh : .en
    }
}

/// Quick phrases: label in my language, spoken in theirs.
struct Phrase: Identifiable {
    let id: Int
    let texts: [Lang: (label: String, say: String)]

    func label(_ l: Lang) -> String { texts[l]?.label ?? "" }
    func say(_ l: Lang) -> String { texts[l]?.say ?? "" }

    static let all: [Phrase] = [
        Phrase(id: 1, texts: [
            .zh: ("请再说一遍", "不好意思，能再说一遍吗？"),
            .yue: ("再講一次", "唔好意思，可唔可以再講一次？"),
            .en: ("Say again", "Sorry, could you say that again?"),
            .fr: ("Répéter", "Pardon, pouvez-vous répéter, s'il vous plaît ?"),
            .ja: ("もう一度", "すみません、もう一度言っていただけますか？"),
            .ko: ("다시 한 번", "죄송한데, 다시 한 번 말씀해 주시겠어요?"),
        ]),
        Phrase(id: 2, texts: [
            .zh: ("请说慢一点", "能说慢一点吗？"),
            .yue: ("講慢啲", "可唔可以講慢少少？"),
            .en: ("Slower", "Could you speak a little slower, please?"),
            .fr: ("Plus lentement", "Pourriez-vous parler un peu plus lentement, s'il vous plaît ?"),
            .ja: ("ゆっくり", "もう少しゆっくり話していただけますか？"),
            .ko: ("천천히", "조금 천천히 말씀해 주시겠어요?"),
        ]),
        Phrase(id: 3, texts: [
            .zh: ("让我想一下", "让我想一下。"),
            .yue: ("等我諗吓", "等我諗一諗先。"),
            .en: ("Let me think", "Let me think for a second."),
            .fr: ("Je réfléchis", "Laissez-moi réfléchir une seconde."),
            .ja: ("考えます", "少し考えさせてください。"),
            .ko: ("잠깐만요", "잠깐 생각 좀 해 볼게요."),
        ]),
        Phrase(id: 4, texts: [
            .zh: ("说简单一点", "不好意思，我的中文不太好，能说简单一点吗？"),
            .yue: ("講簡單啲", "唔好意思，我廣東話唔係好好，可唔可以講簡單啲？"),
            .en: ("Simpler", "Sorry, my English isn't great. Could you say it more simply?"),
            .fr: ("Plus simple", "Désolé, mon français n'est pas très bon. Pourriez-vous le dire plus simplement ?"),
            .ja: ("簡単に", "すみません、日本語があまり得意ではないので、もう少し簡単に言っていただけますか？"),
            .ko: ("쉽게", "죄송해요, 한국어를 잘 못해서요. 좀 더 쉽게 말씀해 주시겠어요?"),
        ]),
        Phrase(id: 5, texts: [
            .zh: ("能写下来吗", "能帮我写下来吗？"),
            .yue: ("寫低佢", "可唔可以幫我寫低？"),
            .en: ("Write it down", "Could you write that down for me, please?"),
            .fr: ("Par écrit", "Pourriez-vous me l'écrire, s'il vous plaît ?"),
            .ja: ("書いて", "書いていただけますか？"),
            .ko: ("써 주세요", "적어 주실 수 있나요?"),
        ]),
        Phrase(id: 6, texts: [
            .zh: ("我明白了", "好的，我明白了，谢谢。"),
            .yue: ("我明白", "好，我明白喇，唔該晒。"),
            .en: ("I understand", "Okay, I understand. Thank you."),
            .fr: ("Je comprends", "D'accord, je comprends. Merci."),
            .ja: ("わかりました", "わかりました。ありがとうございます。"),
            .ko: ("알겠습니다", "네, 알겠습니다. 감사합니다."),
        ]),
    ]
}
