import AVFoundation
import Foundation
import Observation
import UIKit

enum Mode: String, CaseIterable, Identifiable {
    case chat, lecture
    var id: String { rawValue }
    var title: String { self == .chat ? "对话" : "会议演讲" }
}

/// Conversation setting (named TalkScene so it does not clash with SwiftUI.Scene).
enum TalkScene: String, CaseIterable, Identifiable {
    case work, hospital, school, shop, phone, daily
    var id: String { rawValue }
    var title: String {
        switch self {
        case .work: return "工作"
        case .hospital: return "医院"
        case .school: return "学校"
        case .shop: return "购物"
        case .phone: return "电话"
        case .daily: return "日常"
        }
    }
    var domain: String {
        switch self {
        case .work: return "Supermarket job in Canada: supervisor, coworkers, customers, aisles, shifts, breaks"
        case .hospital: return "Clinic, hospital or pharmacy in Canada: symptoms, appointments, medication, OHIP"
        case .school: return "Parent talking with the child's school teacher or staff in Canada"
        case .shop: return "Shopping in Canada: prices, sizes, receipts, returns, exchanges"
        case .phone: return "Phone call with a company or office in Canada"
        case .daily: return "Everyday small talk in Canada"
        }
    }
}

extension TalkScene {
    /// Words that come up in this scene, passed to Soniox as context terms so it
    /// favours them ("garlic" over "got it").
    var terms: [String] {
        switch self {
        case .work, .shop: return TalkScene.grocery
        default: return []
        }
    }
    static let grocery: [String] = [
        "garlic", "ginger", "green onion", "scallion", "onion", "shallot", "cilantro", "bok choy",
        "Shanghai bok choy", "napa cabbage", "cabbage", "gai lan", "choy sum", "spinach", "lettuce", "celery",
        "broccoli", "cauliflower", "eggplant", "zucchini", "cucumber", "bell pepper", "chili pepper", "jalapeño",
        "tomato", "potato", "sweet potato", "yam", "taro", "carrot", "daikon", "radish",
        "lotus root", "bean sprouts", "snow peas", "green beans", "corn", "mushroom", "shiitake", "enoki",
        "king oyster mushroom", "tofu", "bean curd", "pumpkin", "squash", "bitter melon", "winter melon", "okra",
        "asparagus", "kale", "basil", "lemongrass", "mango", "papaya", "durian", "lychee",
        "longan", "dragon fruit", "persimmon", "pomelo", "mandarin orange", "grapefruit", "kiwi", "avocado",
        "banana", "pineapple", "watermelon", "cantaloupe", "honeydew", "blueberries", "strawberries", "grapes",
        "pear", "Asian pear", "apple", "peach", "plum", "cherries", "rice", "jasmine rice",
        "rice noodles", "vermicelli", "udon", "ramen", "dumplings", "soy sauce", "oyster sauce", "sesame oil",
        "vinegar", "flour", "sugar", "salt", "eggs", "milk", "yogurt", "butter",
        "cheese", "bread", "pork belly", "ground pork", "spare ribs", "chicken thighs", "chicken breast", "chicken wings",
        "beef", "brisket", "lamb", "shrimp", "prawns", "salmon", "tilapia", "squid",
        "scallops", "crab", "lobster", "produce", "aisle", "shelf", "bin", "pallet",
        "cart", "basket", "scale", "price tag", "barcode", "receipt", "refund", "exchange",
        "loyalty card", "PC Optimum", "debit", "cashier", "checkout", "self-checkout", "bag", "expiry date",
        "best before", "markdown", "on sale", "restock", "inventory", "cooler", "freezer", "backroom",
        "shift", "break", "supervisor", "manager", "coworker", "customer",
    ]
}

/// User terms first, then extra ones, without duplicates.
func mergeTerms(_ user: [String], _ extra: [String], max: Int = 400) -> [String] {
    var out: [String] = []
    var seen = Set<String>()
    for t in user + extra where seen.insert(t.lowercased()).inserted {
        out.append(t)
        if out.count >= max { break }
    }
    return out
}

/// Words spelled out letter by letter ("G-A-R-L-I-C") → ["garlic"].
func spelledWords(_ text: String) -> [String] {
    guard let re = try? NSRegularExpression(pattern: "(?<![A-Za-z])[A-Za-z](?:[-.][A-Za-z]){2,}(?![A-Za-z])") else { return [] }
    var out: [String] = []
    for m in re.matches(in: text, range: NSRange(text.startIndex..., in: text)) {
        guard let r = Range(m.range, in: text) else { continue }
        let word = text[r].filter { $0 != "-" && $0 != "." }.lowercased()
        if !out.contains(word) { out.append(word) }
    }
    return out
}

/// A message the user typed instead of speaking.
struct TypedEntry: Identifiable, Equatable {
    let id = UUID()
    let after: Int          // number of utterances that existed when it was sent
    let original: String
    var translation = ""
    var target: Lang
    var pending = true
    var error: String?
}

/// One row of the transcript: something said, or something typed.
enum TimelineItem: Identifiable {
    case spoken(Utterance)
    case typed(TypedEntry)

    var id: String {
        switch self {
        case .spoken(let u): return "s\(u.id)"
        case .typed(let t): return "t\(t.id.uuidString)"
        }
    }
}

enum Prefs {
    static let scene = "scene", topic = "topic", terms = "terms", mode = "mode", fontSize = "fontSize"
    static let chatgptModel = "chatgptModel", chatgptModels = "chatgptModels"
    static let suggestEnabled = "suggestEnabled"
    static let polishEnabled = "polishEnabled"
    static let correctEnabled = "correctEnabled"
    static let autoSpeak = "autoSpeak"
    static let autoMinutes = "autoMinutes"

    /// In meeting mode, write the minutes when listening stops.
    static var autoMinutesOn: Bool { UserDefaults.standard.object(forKey: autoMinutes) as? Bool ?? true }

    /// When I speak my own language, read the translation aloud for the other person.
    static var autoSpeakOn: Bool { UserDefaults.standard.object(forKey: autoSpeak) as? Bool ?? true }

    /// ChatGPT re-translates each finished sentence unless switched off.
    static var polishOn: Bool { UserDefaults.standard.object(forKey: polishEnabled) as? Bool ?? true }

    /// ChatGPT shows the correct version of each English sentence unless switched off.
    static var correctOn: Bool { UserDefaults.standard.object(forKey: correctEnabled) as? Bool ?? true }

    /// Reply suggestions are on unless the user switched them off.
    static var suggestionsOn: Bool { UserDefaults.standard.object(forKey: suggestEnabled) as? Bool ?? true }
}

/// One listening session: microphone → Soniox → transcript.
@MainActor
@Observable
final class TalkSession {
    var mode: Mode = Mode(rawValue: UserDefaults.standard.string(forKey: Prefs.mode) ?? "") ?? .chat {
        didSet { UserDefaults.standard.set(mode.rawValue, forKey: Prefs.mode) }
    }
    private(set) var running = false
    private(set) var status = "未开始"
    private(set) var level: Float = 0
    private(set) var utterances: [Utterance] = []
    private(set) var revision = 0
    private(set) var speakerNumbers: [String: Int] = [:]
    var me: Set<String> = []
    var errorMessage: String?
    /// A short note shown over the captions for a few seconds.
    var notice: String?
    private(set) var suggestions: [Suggestion] = []
    private(set) var typed: [TypedEntry] = []
    private(set) var suggestStatus: SuggestStatus = .idle
    private var suggestTask: Task<Void, Never>?
    private var lastSuggestKey = ""
    /// Fluent ChatGPT translations of finished sentences, keyed by their English text.
    private(set) var polished: [String: String] = [:]
    @ObservationIgnored private var polishedLang: [String: Lang] = [:]
    @ObservationIgnored private var polishing: Set<String> = []
    /// ChatGPT's corrected English, keyed by the English sentence ("" = it was already fine).
    private(set) var corrected: [String: String] = [:]
    @ObservationIgnored private var correcting: Set<String> = []
    @ObservationIgnored private var spokenKeys: Set<String> = []
    /// Language pair, fixed for the length of a listening session.
    private(set) var mine: Lang = LangPrefs.mine
    private(set) var theirs: Lang = LangPrefs.theirs

    private var finals: [Token] = []
    private var nonFinals: [Token] = []
    private var sessionNo = 0
    private var audio: AudioCapture?
    private var client: SonioxClient?
    private var stopping = false
    private var interruptionObserver: NSObjectProtocol?
    @ObservationIgnored private var keepaliveTask: Task<Void, Never>?

    // MARK: speakers

    /// Names the user gave to speakers ("发言人 2" → "Linda").
    private(set) var customNames: [String: String] = [:]

    func renameSpeaker(_ key: String, to name: String) {
        let n = name.trimmingCharacters(in: .whitespacesAndNewlines)
        customNames[key] = n.isEmpty ? nil : String(n.prefix(30))
    }

    func speakerName(_ key: String) -> String {
        if me.contains(key) { return "我" }
        if let custom = customNames[key] { return custom }
        let n = speakerNumbers[key] ?? 1
        if mode == .lecture { return "发言人 \(n)" }
        return speakerNumbers.count <= 1 ? "对方" : "对方 \(n)"
    }

    /// Spoken by me: tagged as me, or spoken in my language.
    func isMine(_ u: Utterance) -> Bool {
        me.contains(u.speaker) || u.lang == mine
    }

    /// Text of this utterance in a given language: the original or the
    /// translation, whichever is in that language. Lines recorded under an
    /// earlier language pair fall back sensibly (original on their side,
    /// translation on mine) instead of showing the same text twice.
    func text(_ u: Utterance, in lang: Lang) -> String {
        let orig = u.lang ?? theirs
        let trans = polishedLang[u.enText] ?? u.transLang ?? (orig == mine ? theirs : mine)
        if orig == lang { return u.enText }
        if trans == lang { return translation(for: u) }
        let other = lang == mine ? theirs : mine
        if orig == other { return translation(for: u) }
        if trans == other { return u.enText }
        return lang == mine ? translation(for: u) : u.enText
    }

    /// Pick up language changes made in Settings (only while not listening).
    func reloadLanguages() {
        guard !running else { return }
        mine = LangPrefs.mine
        theirs = LangPrefs.theirs
        PhraseBook.shared.ensure(mine)
        PhraseBook.shared.ensure(theirs)
    }

    func toggleMe(_ key: String) {
        if me.contains(key) { me.remove(key) } else { me.insert(key) }
    }

    var distinctSpeakers: Int { Set(utterances.map(\.speaker)).count }

    /// Everything said so far, for the meeting minutes.
    func meetingLines() -> [MeetingLine] {
        timeline.compactMap { item -> MeetingLine? in
            switch item {
            case .spoken(let u):
                guard !u.enText.isEmpty else { return nil }
                return MeetingLine(speaker: speakerName(u.speaker), text: u.enText, translation: translation(for: u))
            case .typed(let t):
                guard !t.translation.isEmpty else { return nil }
                return MeetingLine(speaker: "我（打字）", text: t.original, translation: t.translation)
            }
        }
    }

    // MARK: start / stop

    func start() async {
        guard !running else { return }
        guard let key = Keychain.get(Keychain.sonioxAccount), !key.isEmpty else {
            errorMessage = "请先点右上角的设置，填写 Soniox API Key"
            return
        }
        guard await AudioCapture.requestPermission() else {
            errorMessage = "没有麦克风权限：请到 iPhone 设置 → EasyTalk，打开麦克风"
            return
        }
        errorMessage = nil
        mine = LangPrefs.mine
        theirs = LangPrefs.theirs
        running = true
        stopping = false
        status = "连接中…"
        sessionNo += 1
        let sn = sessionNo

        let client = SonioxClient()
        self.client = client
        client.onMessage = { [weak self] msg in
            Task { @MainActor in self?.handle(msg, session: sn) }
        }
        client.onClose = { [weak self] err in
            Task { @MainActor in self?.closed(err, session: sn) }
        }
        client.connect(apiKey: key, config: makeConfig())

        let audio = AudioCapture()
        audio.onChunk = { [weak self, weak client] data, peak in
            client?.sendAudio(data)
            Task { @MainActor in self?.level = peak }
        }
        do {
            try audio.start()
            self.audio = audio
            status = "正在听"
            Speaker.shared.recording = true
            UIApplication.shared.isIdleTimerDisabled = true
            interruptionObserver = NotificationCenter.default.addObserver(
                forName: AVAudioSession.interruptionNotification, object: nil, queue: .main
            ) { [weak self] note in
                guard let raw = note.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt,
                      let type = AVAudioSession.InterruptionType(rawValue: raw) else { return }
                Task { @MainActor in
                    if type == .began { self?.interrupted() } else { self?.interruptionEnded() }
                }
            }
        } catch {
            errorMessage = "麦克风启动失败：\(error.localizedDescription)"
            client.cancel()
            finishStop()
        }
    }

    func stop() {
        guard running, !stopping else { return }
        stopping = true
        status = "正在收尾…"
        audio?.stop()
        audio = nil
        client?.end()
        let sn = sessionNo
        Task { @MainActor in
            try? await Task.sleep(for: .seconds(4))
            if self.sessionNo == sn, self.running { self.client?.cancel() }
        }
    }

    func clear() {
        finals = []
        customNames = [:]
        nonFinals = []
        me = []
        speakerNumbers = [:]
        suggestTask?.cancel()
        suggestions = []
        suggestStatus = .idle
        lastSuggestKey = ""
        polished = [:]
        polishedLang = [:]
        polishing = []
        corrected = [:]
        correcting = []
        spokenKeys = []
        typed = []
        rebuild()
    }

    // MARK: timeline & typed text

    /// Spoken utterances and typed messages, in the order they happened.
    var timeline: [TimelineItem] {
        var items: [TimelineItem] = []
        var k = 0
        for (i, u) in utterances.enumerated() {
            while k < typed.count, typed[k].after <= i { items.append(.typed(typed[k])); k += 1 }
            if !u.enText.isEmpty || !u.zhText.isEmpty { items.append(.spoken(u)) }
        }
        while k < typed.count { items.append(.typed(typed[k])); k += 1 }
        return items
    }

    /// Translate a typed message with ChatGPT: my language -> theirs, anything else -> mine.
    func sendTyped(_ raw: String) {
        let text = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty else { return }
        let entry = TypedEntry(after: utterances.count, original: text, target: theirs)
        typed.append(entry)
        revision += 1
        let index = typed.count - 1
        guard ChatGPTStore.connected else {
            typed[index].pending = false
            typed[index].error = "还没有连接 ChatGPT，请在设置里连接后再试"
            return
        }
        let defaults = UserDefaults.standard
        let glossary = parseTerms(defaults.string(forKey: Prefs.terms) ?? "").translations
        let context = utterances.map(\.enText).filter { !$0.isEmpty }.suffix(4)
        let prompt = buildPolishPrompt(setting: settingDescription, glossary: glossary,
                                       context: Array(context), text: text)
        let instructions = typedInstructions(mine: mine, theirs: theirs)
        let model = defaults.string(forKey: Prefs.chatgptModel).flatMap { $0.isEmpty ? nil : $0 } ?? "gpt-6-luna"
        let (m, t) = (mine, theirs)
        Task { [weak self] in
            var out = ""
            var failure: String?
            do {
                for try await d in ChatGPTClient.streamText(model: model, instructions: instructions, userText: prompt) {
                    out += d
                }
            } catch {
                failure = friendlyChatGPTError(error).replacingOccurrences(of: "建议回答", with: "翻译")
            }
            guard let self, index < self.typed.count, self.typed[index].id == entry.id else { return }
            self.typed[index].pending = false
            if let parsed = parseTyped(out, mine: m, theirs: t) {
                let (target, translation) = parsed
                self.typed[index].target = target
                self.typed[index].translation = target.noSpaces ? Utterance.tidyChinese(translation) : translation
                if target == t, Prefs.autoSpeakOn { Speaker.shared.speak(self.typed[index].translation, lang: t) }
            } else {
                self.typed[index].error = failure ?? "翻译失败，请再试一次"
            }
            self.revision += 1
        }
    }

    func askItem(for t: TypedEntry) -> AskItem {
        AskItem(original: t.original, translation: t.translation,
                context: utterances.map(\.enText).filter { !$0.isEmpty }.suffix(6).map { "THEM: \($0)" },
                setting: settingDescription, mine: mine)
    }

    // MARK: Soniox

    private func makeConfig() -> [String: Any] {
        let defaults = UserDefaults.standard
        let scene = TalkScene(rawValue: defaults.string(forKey: Prefs.scene) ?? "") ?? .work
        let topic = (defaults.string(forKey: Prefs.topic) ?? "").trimmingCharacters(in: .whitespaces)
        var general: [[String: String]]
        if mode == .lecture {
            general = [["key": "domain", "value": "Meeting, lecture or presentation"]]
            if !topic.isEmpty { general.append(["key": "topic", "value": topic]) }
        } else {
            general = [["key": "domain", "value": scene.domain]]
        }
        general.append(["key": "location", "value": "Mississauga, Ontario, Canada"])
        if mine == .yue || theirs == .yue {
            general.append(["key": "chinese_variety", "value": "The Chinese speech is Cantonese (Hong Kong)"])
        }
        var context: [String: Any] = ["general": general]
        let parsed = parseTerms(defaults.string(forKey: Prefs.terms) ?? "")
        let allTerms = mergeTerms(parsed.terms, scene.terms)
        if !allTerms.isEmpty { context["terms"] = allTerms }
        if !parsed.translations.isEmpty { context["translation_terms"] = parsed.translations }

        var config: [String: Any] = [
            "model": "stt-rt-v5",
            "audio_format": "pcm_s16le",
            "sample_rate": 16000,
            "num_channels": 1,
            "language_hints": [theirs.sonioxCode, mine.sonioxCode],
            "enable_language_identification": true,
            "enable_speaker_diarization": true,
            "enable_endpoint_detection": true,
            "max_endpoint_delay_ms": 1500,
            "translation": ["type": "two_way", "language_a": theirs.sonioxCode, "language_b": mine.sonioxCode],
            "context": context,
        ]
        if mode == .lecture {
            config["endpoint_latency_adjustment_level"] = 1
            config["endpoint_sensitivity"] = 0.5
        }
        return config
    }

    private func handle(_ msg: SonioxMessage, session: Int) {
        guard session == sessionNo else { return }
        if let code = msg.errorCode {
            let hint = code == 402 ? "（Soniox 余额不足，请到控制台充值）" : ""
            errorMessage = "Soniox 错误 \(code)\(hint)：\(msg.errorMessage ?? msg.errorType ?? "")"
            stopping = true
            client?.cancel()
            finishStop()
            return
        }
        var nf: [Token] = []
        var sawEnd = false
        for var t in msg.tokens ?? [] where !t.text.isEmpty {
            if let s = t.speaker { t.speaker = "\(session):\(s)" }
            if t.isFinal {
                finals.append(t)
                if t.text == "<end>" { sawEnd = true }
            } else {
                nf.append(t)
            }
        }
        nonFinals = nf
        rebuild()
        if sawEnd {
            polishFinished()
            correctFinished()
            learnSpelled()
            if mode == .chat {
                maybeSuggest()
                maybeAutoSpeak()
            }
        }
        if msg.finished == true { client?.cancel() }
    }

    private func closed(_ error: Error?, session: Int) {
        guard session == sessionNo, running else { return }
        if !stopping {
            errorMessage = "连接断开了" + (error.map { "：\($0.localizedDescription)" } ?? "")
        }
        finishStop()
    }

    /// Something else took the microphone (e.g. a phone call): pause, keep the
    /// Soniox stream alive, and wait for the interruption to end.
    private func interrupted() {
        guard running, !stopping, keepaliveTask == nil else { return }
        status = "已暂停（被打断）"
        level = 0
        keepaliveTask = Task { [weak self] in
            while !Task.isCancelled {
                self?.client?.keepalive()
                try? await Task.sleep(for: .seconds(15))
            }
        }
    }

    private func interruptionEnded() {
        guard running, !stopping else { return }
        keepaliveTask?.cancel()
        keepaliveTask = nil
        do {
            try audio?.resume()
            status = "正在听"
        } catch {
            errorMessage = "被打断后无法恢复收音，请重新点「开始」"
            stop()
        }
    }

    private func finishStop() {
        keepaliveTask?.cancel()
        keepaliveTask = nil
        running = false
        stopping = false
        audio?.stop()
        audio = nil
        client = nil
        nonFinals = []
        level = 0
        Speaker.shared.recording = false
        micMuted.value = false
        rebuild()
        status = errorMessage == nil ? "已停止" : "出错"
        UIApplication.shared.isIdleTimerDisabled = false
        if let o = interruptionObserver { NotificationCenter.default.removeObserver(o) }
        interruptionObserver = nil
    }

    // MARK: polished translation

    /// The best Chinese we have for this utterance.
    func translation(for u: Utterance) -> String {
        polished[u.enText] ?? u.zhText
    }

    /// The setting, as described to ChatGPT.
    var settingDescription: String {
        let defaults = UserDefaults.standard
        if mode == .lecture {
            let topic = (defaults.string(forKey: Prefs.topic) ?? "").trimmingCharacters(in: .whitespaces)
            return topic.isEmpty ? "A meeting, lecture or presentation." : "A meeting or lecture about: \(topic)"
        }
        return (TalkScene(rawValue: defaults.string(forKey: Prefs.scene) ?? "") ?? .work).promptSetting
    }

    /// What to send to ChatGPT when the user long-presses a caption.
    func askItem(for u: Utterance) -> AskItem {
        let spoken = utterances.filter { !$0.enText.isEmpty }
        let before = spoken.prefix { $0.id != u.id }.suffix(6)
        let context = before.map { "\(isMine($0) ? "ME" : "THEM"): \($0.enText)" }
        let orig = u.enText.isEmpty ? translation(for: u) : u.enText
        return AskItem(original: orig, translation: text(u, in: mine), context: context,
                       setting: settingDescription, mine: mine)
    }

    /// A spelled-out word means recognition missed it: add it to the word list
    /// so Soniox favours it from the next start.
    private func learnSpelled() {
        let defaults = UserDefaults.standard
        let current = defaults.string(forKey: Prefs.terms) ?? ""
        var known = Set(parseTerms(current).terms.map { $0.lowercased() })
        var added: [String] = []
        for u in utterances.suffix(3) where u.ended {
            for w in spelledWords(u.enText) where w.count >= 3 && known.insert(w).inserted {
                added.append(w)
            }
        }
        guard !added.isEmpty else { return }
        let trimmed = current.trimmingCharacters(in: .whitespacesAndNewlines)
        defaults.set((trimmed.isEmpty ? "" : trimmed + "\n") + added.joined(separator: "\n"), forKey: Prefs.terms)
        notice = "已把 \(added.joined(separator: "、")) 加入词表，下次点「开始」时生效"
    }

    /// Send each newly finished sentence to ChatGPT for a fluent translation.
    private func polishFinished() {
        guard Prefs.polishOn, ChatGPTStore.connected else { return }
        let defaults = UserDefaults.standard
        let setting = settingDescription
        let glossary = parseTerms(defaults.string(forKey: Prefs.terms) ?? "").translations
        let model = defaults.string(forKey: Prefs.chatgptModel).flatMap { $0.isEmpty ? nil : $0 } ?? "gpt-6-luna"

        let spoken = utterances.filter { !$0.enText.isEmpty }
        for (i, u) in spoken.enumerated().suffix(6) {
            let key = u.enText
            guard u.ended, !u.en.contains(where: { !$0.isFinal }),
                  polished[key] == nil, !polishing.contains(key) else { continue }
            let source = u.lang ?? theirs
            guard source == mine || source == theirs else { continue }
            let target = source == mine ? theirs : mine
            polishing.insert(key)
            let context = spoken[max(0, i - 2)..<i].map(\.enText)
            let prompt = buildPolishPrompt(setting: setting, glossary: glossary, context: context, text: key)
            let instructions = polishInstructions(from: source, to: target)
            Task { [weak self] in
                var out = ""
                do {
                    for try await delta in ChatGPTClient.streamText(model: model, instructions: instructions,
                                                                    userText: prompt) {
                        out += delta
                    }
                    var text = out.trimmingCharacters(in: .whitespacesAndNewlines)
                    if target.noSpaces { text = Utterance.tidyChinese(text) }
                    if !text.isEmpty, self?.polishing.contains(key) == true {
                        self?.polishedLang[key] = target
                        self?.polished[key] = text
                    }
                } catch {
                    // Keep Soniox's translation.
                }
                self?.polishing.remove(key)
            }
        }
    }

    // MARK: English correction

    /// The correct, complete version of an English sentence, when ChatGPT changed something.
    func correction(for u: Utterance) -> String? {
        guard Prefs.correctOn, u.lang == Lang.en, let fix = corrected[u.enText], !fix.isEmpty else { return nil }
        return fix
    }

    /// Ask ChatGPT to fix grammar and usage in each newly finished English sentence.
    private func correctFinished() {
        guard Prefs.correctOn, ChatGPTStore.connected else { return }
        let setting = settingDescription
        let model = UserDefaults.standard.string(forKey: Prefs.chatgptModel).flatMap { $0.isEmpty ? nil : $0 } ?? "gpt-6-luna"
        let spoken = utterances.filter { !$0.enText.isEmpty }
        for (i, u) in spoken.enumerated().suffix(6) {
            let key = u.enText
            guard u.lang == Lang.en, u.ended, !u.en.contains(where: { !$0.isFinal }),
                  corrected[key] == nil, !correcting.contains(key),
                  key.split(separator: " ").count >= 2 else { continue }
            correcting.insert(key)
            let context = spoken[max(0, i - 2)..<i].map(\.enText)
            let prompt = buildCorrectPrompt(setting: setting, context: context, text: key)
            Task { [weak self] in
                var out = ""
                do {
                    for try await delta in ChatGPTClient.streamText(model: model, instructions: correctInstructions,
                                                                    userText: prompt) {
                        out += delta
                    }
                    if self?.correcting.contains(key) == true {
                        self?.corrected[key] = parseCorrection(original: key, output: out) ?? ""
                    }
                } catch {
                    // No correction for this one.
                }
                self?.correcting.remove(key)
            }
        }
    }

    // MARK: suggestions

    private func conversationTurns() -> [Turn] {
        Array(timeline.compactMap { item -> Turn? in
            switch item {
            case .spoken(let u):
                return u.enText.isEmpty ? nil : Turn(isMe: isMine(u), text: u.enText)
            case .typed(let t):
                guard !t.translation.isEmpty, t.target == theirs else { return nil }
                return Turn(isMe: true, text: "\(t.original) (said as: \(t.translation))")
            }
        }.suffix(12))
    }

    /// After the other person finishes a turn, ask ChatGPT for replies.
    private func maybeSuggest() {
        guard Prefs.suggestionsOn else { return }
        let turns = conversationTurns()
        guard let last = turns.last, !last.isMe,
              last.text.split(whereSeparator: \.isWhitespace).count >= 2
                || last.text.filter({ $0.isLetter }).count >= 3 else { return }
        let key = "\(turns.count)|\(last.text)"
        guard key != lastSuggestKey else { return }
        lastSuggestKey = key
        guard ChatGPTStore.connected else {
            suggestStatus = .notConnected
            return
        }
        requestSuggestions(turns)
    }

    /// Called when the user switches suggestions off.
    func clearSuggestions() {
        suggestTask?.cancel()
        suggestions = []
        suggestStatus = .idle
    }

    func refreshSuggestions() {
        let turns = conversationTurns()
        guard !turns.isEmpty else { return }
        guard ChatGPTStore.connected else {
            suggestStatus = .notConnected
            return
        }
        requestSuggestions(turns)
    }

    private func requestSuggestions(_ turns: [Turn]) {
        suggestTask?.cancel()
        suggestions = []
        suggestStatus = .thinking
        let defaults = UserDefaults.standard
        let scene = TalkScene(rawValue: defaults.string(forKey: Prefs.scene) ?? "") ?? .work
        let prompt = buildSuggestionPrompt(scene: scene, turns: turns)
        let instructions = suggestInstructions(mine: mine, theirs: theirs)
        let model = defaults.string(forKey: Prefs.chatgptModel).flatMap { $0.isEmpty ? nil : $0 } ?? "gpt-6-luna"
        suggestTask = Task { [weak self] in
            let started = Date()
            var buf = ""
            do {
                for try await delta in ChatGPTClient.streamText(model: model, instructions: instructions,
                                                                userText: prompt) {
                    buf += delta
                    while let nl = buf.firstIndex(of: "\n") {
                        let line = String(buf[..<nl])
                        buf.removeSubrange(...nl)
                        self?.addSuggestion(line)
                    }
                }
                guard !Task.isCancelled else { return }
                self?.addSuggestion(buf)
                self?.suggestStatus = .done(seconds: Date().timeIntervalSince(started))
            } catch {
                guard !Task.isCancelled else { return }
                self?.suggestStatus = .failed(friendlyChatGPTError(error))
            }
        }
    }

    private func addSuggestion(_ line: String) {
        guard suggestions.count < 3, let item = parseSuggestionLine(line) else { return }
        suggestions.append(Suggestion(id: suggestions.count, say: item.en, meaning: item.zh))
    }

    // MARK: speak my words in their language

    /// When I finish a sentence in my own language, read its translation aloud.
    private func maybeAutoSpeak() {
        guard Prefs.autoSpeakOn,
              let u = utterances.last(where: { $0.ended && !$0.enText.isEmpty }),
              u.lang == mine, !spokenKeys.contains(u.enText) else { return }
        let key = u.enText
        spokenKeys.insert(key)
        // Wait briefly for the polished translation (or for Soniox's to finish arriving).
        let wait: Double = (Prefs.polishOn && ChatGPTStore.connected) ? 3.0 : 1.0
        Task { [weak self] in
            let deadline = Date().addingTimeInterval(wait)
            while Date() < deadline {
                if self?.polished[key] != nil { break }
                try? await Task.sleep(for: .milliseconds(150))
            }
            guard let self, self.running,
                  let latest = self.utterances.first(where: { $0.enText == key }) else { return }
            Speaker.shared.speak(self.text(latest, in: self.theirs), lang: self.theirs)
        }
    }

    /// Soniox reports language codes ("zh" also for Cantonese); turn them into our languages.
    private func remap(_ votes: [String: Int]) -> [String: Int] {
        var out: [String: Int] = [:]
        for (code, n) in votes {
            let key = code == mine.sonioxCode ? mine.rawValue
                : code == theirs.sonioxCode ? theirs.rawValue : code
            out[key, default: 0] += n
        }
        return out
    }

    private func rebuild() {
        utterances = buildUtterances(finals + nonFinals).map {
            var u = $0
            u.langVotes = remap(u.langVotes)
            u.transVotes = remap(u.transVotes)
            return u
        }
        for u in utterances where speakerNumbers[u.speaker] == nil {
            speakerNumbers[u.speaker] = speakerNumbers.count + 1
        }
        revision += 1
    }
}
