import SwiftUI
import UIKit

struct ContentView: View {
    @State private var session = TalkSession()
    @State private var showSettings = false
    @State private var confirmClear = false
    @State private var askItem: AskItem?
    @State private var typedText = ""
    @State private var meetingID: UUID?          // this meeting's saved record
    @State private var minutesFor: MinutesRef?
    @State private var showMeetings = false
    @State private var renaming: String?         // speaker key being renamed
    @State private var newName = ""
    @FocusState private var typing: Bool
    @AppStorage(Prefs.fontSize) private var fontSize: Double = 24
    @AppStorage("zhOnly") private var mineOnly = false
    @AppStorage(Prefs.suggestEnabled) private var suggestOn = true
    @AppStorage(Prefs.autoSpeak) private var autoSpeak = true

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                Picker("模式", selection: $session.mode) {
                    ForEach(Mode.allCases) { Text($0.title).tag($0) }
                }
                .pickerStyle(.segmented)
                .padding(.horizontal)
                .padding(.top, 8)
                .disabled(session.running)

                Text("\(session.theirs.title) ⇄ \(session.mine.title)")
                    .font(.caption)
                    .foregroundStyle(.secondary)
                    .padding(.vertical, 4)

                transcript
                    .overlay(alignment: .top) {
                        if let note = session.notice {
                            Text(note)
                                .font(.footnote)
                                .padding(.horizontal, 12).padding(.vertical, 8)
                                .background(.thinMaterial, in: Capsule())
                                .padding(.top, 6)
                                .transition(.opacity)
                                .task(id: note) {
                                    try? await Task.sleep(for: .seconds(4))
                                    if session.notice == note { session.notice = nil }
                                }
                        }
                    }

                typeBar
                if session.mode == .chat {
                    if suggestOn { SuggestionPanel(session: session) }
                    PhraseBar(session: session, suggestOn: $suggestOn, autoSpeak: $autoSpeak)
                }
                if session.mode == .lecture { lectureBar }
                controls
            }
            .navigationTitle("EasyTalk")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    StatusBadge(text: session.status, running: session.running)
                }
                ToolbarItem(placement: .topBarTrailing) {
                    Button { showSettings = true } label: { Image(systemName: "gearshape") }
                        .disabled(session.running)
                }
            }
            .sheet(isPresented: $showSettings, onDismiss: { session.reloadLanguages() }) { SettingsView() }
            .sheet(item: $askItem) { AskView(item: $0) }
            .sheet(item: $minutesFor) { MinutesSheet(id: $0.id) }
            .sheet(isPresented: $showMeetings) { MeetingListView() }
            .onChange(of: session.running) { was, now in
                // Meeting mode: write the minutes when listening stops.
                if was, !now, session.mode == .lecture, Prefs.autoMinutesOn, ChatGPTStore.connected,
                   session.meetingLines().count >= 3 {
                    makeMinutes()
                }
            }
            .alert("给发言人改名", isPresented: Binding(
                get: { renaming != nil },
                set: { if !$0 { renaming = nil } }
            )) {
                TextField("名字，例如 Linda", text: $newName)
                Button("取消", role: .cancel) { renaming = nil }
                Button("好") {
                    if let key = renaming { session.renameSpeaker(key, to: newName) }
                    renaming = nil
                }
            } message: {
                Text("会议纪要里会用这个名字")
            }
            .onAppear { session.reloadLanguages() }
            .onChange(of: suggestOn) { _, on in
                if !on { session.clearSuggestions() }
            }
            .alert("提示", isPresented: Binding(
                get: { session.errorMessage != nil },
                set: { if !$0 { session.errorMessage = nil } }
            )) {
                Button("好") { session.errorMessage = nil }
            } message: {
                Text(session.errorMessage ?? "")
            }
            .confirmationDialog("清空当前记录？", isPresented: $confirmClear, titleVisibility: .visible) {
                Button("清空", role: .destructive) { session.clear(); meetingID = nil }
            }
        }
    }

    // MARK: transcript

    private var visible: [TimelineItem] { session.timeline }

    private var transcript: some View {
        ScrollViewReader { proxy in
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 12) {
                    if visible.isEmpty { HintView(mode: session.mode, mine: session.mine, theirs: session.theirs) }
                    ForEach(visible) { item in
                        switch item {
                        case .typed(let t):
                            typedBubble(t)
                                .contextMenu { typedMenu(t) }
                                .padding(.leading, 40)
                        case .spoken(let u):
                            if session.mode == .lecture {
                                ParagraphView(big: session.text(u, in: session.mine),
                                              small: session.text(u, in: session.theirs),
                                              speaker: session.distinctSpeakers > 1 ? session.speakerName(u.speaker) : nil,
                                              pending: u.hasPending, fontSize: fontSize, mineOnly: mineOnly,
                                              fix: session.correction(for: u))
                                    .contextMenu { captionMenu(u) }
                            } else {
                                bubble(u)
                                    .contextMenu { captionMenu(u) }
                                    .padding(.leading, session.isMine(u) ? 40 : 0)
                                    .padding(.trailing, session.isMine(u) ? 0 : 40)
                            }
                        }
                    }
                    Color.clear.frame(height: 1).id("bottom")
                }
                .padding()
            }
            .scrollDismissesKeyboard(.interactively)  // drag the chat down to hide the keyboard
            .onChange(of: session.revision) {
                proxy.scrollTo("bottom", anchor: .bottom)
            }
        }
    }

    /// Long-press menu on a caption: copy, or ask ChatGPT about it.
    @ViewBuilder private func captionMenu(_ u: Utterance) -> some View {
        let original = u.enText
        let translated = session.translation(for: u)
        if !original.isEmpty {
            Button { UIPasteboard.general.string = original } label: { Label("复制原文", systemImage: "doc.on.doc") }
        }
        if !translated.isEmpty, translated != original {
            Button { UIPasteboard.general.string = translated } label: { Label("复制翻译", systemImage: "character.book.closed") }
            Button { UIPasteboard.general.string = original + "\n" + translated } label: {
                Label("复制原文和翻译", systemImage: "doc.on.clipboard")
            }
        }
        Divider()
        Button { askItem = session.askItem(for: u) } label: { Label("询问 ChatGPT", systemImage: "sparkles") }
        if !session.me.contains(u.speaker) {
            Button {
                newName = session.customNames[u.speaker] ?? ""
                renaming = u.speaker
            } label: { Label("给「\(session.speakerName(u.speaker))」改名", systemImage: "person.text.rectangle") }
        }
    }

    // MARK: typed text

    private var typeBar: some View {
        HStack(spacing: 8) {
            TextField("输入文字，ChatGPT 翻译…", text: $typedText, axis: .vertical)
                .lineLimit(1...4)
                .textFieldStyle(.roundedBorder)
                .focused($typing)
                .submitLabel(.send)
                .onSubmit(sendTyped)
            Button("翻译", action: sendTyped)
                .buttonStyle(.borderedProminent)
                .disabled(typedText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
        }
        .padding(.horizontal)
        .padding(.vertical, 6)
        .background(.bar)
    }

    private func sendTyped() {
        let text = typedText
        typedText = ""
        typing = false  // hide the keyboard to make room for the translation
        session.sendTyped(text)
    }

    private func typedBubble(_ t: TypedEntry) -> some View {
        let toThem = t.target == session.theirs
        return VStack(alignment: .leading, spacing: 4) {
            HStack {
                Text(toThem || t.pending ? "⌨️ 我" : "⌨️ 查意思")
                    .font(.caption).foregroundStyle(.secondary)
                Spacer()
                if !t.pending, t.error == nil, !t.translation.isEmpty {
                    Button { Speaker.shared.speak(t.translation, lang: t.target) } label: {
                        Image(systemName: "speaker.wave.2.fill")
                    }
                    .buttonStyle(.bordered)
                    .controlSize(.mini)
                }
            }
            if t.pending {
                HStack(spacing: 6) { ProgressView().controlSize(.small); Text("ChatGPT 翻译中…").foregroundStyle(.secondary) }
            } else if let error = t.error {
                Text(error).foregroundStyle(.red)
            } else {
                Text(t.translation).font(.system(size: 21, weight: .semibold)).autoDirection(t.translation)
            }
            Text(t.original.replacingOccurrences(of: "\\n\\s*\\n", with: "\n", options: .regularExpression)).font(.footnote).foregroundStyle(.secondary).autoDirection(t.original)
        }
        .padding(12)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(Color.blue.opacity(0.10), in: RoundedRectangle(cornerRadius: 16))
        .overlay(RoundedRectangle(cornerRadius: 16).strokeBorder(style: StrokeStyle(lineWidth: 1, dash: [4])).foregroundStyle(Color.blue.opacity(0.4)))
        .contentShape(.contextMenuPreview, RoundedRectangle(cornerRadius: 16))
    }

    @ViewBuilder private func typedMenu(_ t: TypedEntry) -> some View {
        Button { UIPasteboard.general.string = t.original } label: { Label("复制原文", systemImage: "doc.on.doc") }
        if !t.translation.isEmpty {
            Button { UIPasteboard.general.string = t.translation } label: { Label("复制翻译", systemImage: "character.book.closed") }
            Divider()
            Button { askItem = session.askItem(for: t) } label: { Label("询问 ChatGPT", systemImage: "sparkles") }
        }
    }

    private func bubble(_ u: Utterance) -> some View {
        let isMe = session.isMine(u)
        let inTheirs = session.text(u, in: session.theirs)
        let inMine = session.text(u, in: session.mine)
        let theirs = session.theirs
        let speak: (() -> Void)? = (isMe && !inTheirs.isEmpty)
            ? { Speaker.shared.speak(inTheirs, lang: theirs) }
            : nil
        return BubbleView(
            isMe: isMe,
            tag: isMe ? (session.me.contains(u.speaker) ? "我 · 不是我" : "我")
                      : "\(session.speakerName(u.speaker)) · 这是我?",
            // The other person's words: their language small, my language big.
            // My words: my language small, their language big (to show or play to them).
            primary: isMe ? inTheirs : inMine,
            secondary: isMe ? inMine : inTheirs,
            pending: u.hasPending,
            onTag: { session.toggleMe(u.speaker) },
            onSpeak: speak,
            fix: session.correction(for: u)
        )
    }

    // MARK: bars

    private var lectureBar: some View {
        HStack(spacing: 10) {
            Toggle("仅看\(session.mine.title)", isOn: $mineOnly)
                .toggleStyle(.button)
            Spacer()
            Button { makeMinutes() } label: { Label("纪要", systemImage: "list.bullet.clipboard") }
                .buttonStyle(.borderedProminent)
                .disabled(visible.isEmpty)
            Menu {
                Button { fontSize = min(40, fontSize + 2) } label: { Label("字大一点", systemImage: "textformat.size.larger") }
                Button { fontSize = max(18, fontSize - 2) } label: { Label("字小一点", systemImage: "textformat.size.smaller") }
                ShareLink(item: exportText) { Label("导出全文", systemImage: "square.and.arrow.up") }
                    .disabled(visible.isEmpty)
                Button { showMeetings = true } label: { Label("会议记录", systemImage: "clock.arrow.circlepath") }
            } label: {
                Image(systemName: "ellipsis.circle").font(.title3)
            }
        }
        .buttonStyle(.bordered)
        .padding(.horizontal)
        .padding(.vertical, 8)
        .background(.bar)
    }

    private var controls: some View {
        VStack(spacing: 0) {
            GeometryReader { g in
                Rectangle().fill(.green)
                    .frame(width: g.size.width * CGFloat(min(1, session.level * 1.4)))
            }
            .frame(height: 3)
            HStack(spacing: 12) {
                Button("清空") { confirmClear = true }
                    .disabled(session.running || visible.isEmpty)
                Button {
                    if session.running { session.stop() } else { Task { await session.start() } }
                } label: {
                    Text(session.running ? "停止" : "开始")
                        .font(.title3.bold())
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 10)
                }
                .buttonStyle(.borderedProminent)
                .tint(session.running ? Color.red : Color.blue)
            }
            .padding()
        }
        .background(.bar)
    }

    /// Save this meeting's transcript and have ChatGPT write the minutes.
    private func makeMinutes() {
        let lines = session.meetingLines()
        guard !lines.isEmpty else { return }
        let store = MeetingStore.shared
        var r = meetingID.flatMap { store.record($0) } ?? MeetingRecord()
        r.topic = (UserDefaults.standard.string(forKey: Prefs.topic) ?? "").trimmingCharacters(in: .whitespaces)
        r.mine = session.mine.rawValue
        r.lines = lines
        store.save(r)
        meetingID = r.id
        store.generate(r.id)
        minutesFor = MinutesRef(id: r.id)
    }

    private var exportText: String {
        let multi = session.distinctSpeakers > 1
        var lines = ["EasyTalk \(Date().formatted(date: .abbreviated, time: .shortened))"]
        let topic = UserDefaults.standard.string(forKey: Prefs.topic) ?? ""
        if session.mode == .lecture, !topic.isEmpty { lines.append("主题：\(topic)") }
        lines.append("")
        for item in visible {
            let a: String, b: String
            switch item {
            case .typed(let t):
                guard !t.translation.isEmpty else { continue }
                lines.append("【我（打字）】")
                a = t.original
                b = t.translation
            case .spoken(let u):
                if multi { lines.append("【\(session.speakerName(u.speaker))】") }
                a = session.text(u, in: session.theirs)
                b = session.text(u, in: session.mine)
            }
            if !a.isEmpty { lines.append(a) }
            if !b.isEmpty { lines.append(b) }
            lines.append("")
        }
        return lines.joined(separator: "\n")
    }
}

// MARK: - pieces

struct StatusBadge: View {
    let text: String
    let running: Bool
    var body: some View {
        HStack(spacing: 6) {
            Circle().fill(running ? Color.green : Color.gray).frame(width: 8, height: 8)
            Text(text).font(.footnote).foregroundStyle(.secondary)
        }
        .fixedSize()
        .padding(.horizontal, 4)
    }
}

struct HintView: View {
    let mode: Mode
    let mine: Lang
    let theirs: Lang
    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            if mode == .chat {
                Text("点下方「开始」，把手机放在你和对方之间。")
                Text("对方说\(theirs.title)：显示原文和**大字\(mine.title)**。")
                Text("你说\(mine.title)：自动翻译成\(theirs.title)并朗读给对方听（🔊 可关）。")
                Text("如果你也说\(theirs.title)，点那条字幕上的标签，把自己标成「我」。")
            } else {
                Text("点下方「开始」，把手机朝向讲话的人。")
                Text("\(mine.title)在上、\(theirs.title)在下；可以在设置里填会议主题，识别专业词会更准。")
            }
            Text("锁屏后会继续收音。不保存录音；清空后记录就没了。")
                .foregroundStyle(.secondary)
        }
        .font(.callout)
        .padding()
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(Color(.secondarySystemBackground), in: RoundedRectangle(cornerRadius: 14))
    }
}

struct BubbleView: View {
    let isMe: Bool
    let tag: String
    let primary: String
    let secondary: String
    let pending: Bool
    let onTag: () -> Void
    let onSpeak: (() -> Void)?
    var fix: String? = nil

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            HStack {
                Button(action: onTag) { Text(tag).font(.caption) }
                    .buttonStyle(.bordered)
                    .controlSize(.mini)
                Spacer()
                if let onSpeak {
                    Button(action: onSpeak) { Image(systemName: "speaker.wave.2.fill") }
                        .buttonStyle(.bordered)
                        .controlSize(.mini)
                        .accessibilityLabel("朗读")
                }
            }
            if isMe {
                if !primary.isEmpty {
                    Text(primary).font(.system(size: 21, weight: .semibold))
                        .autoDirection(primary)
                }
                if !secondary.isEmpty {
                    Text(secondary).font(.footnote).foregroundStyle(.secondary)
                        .autoDirection(secondary)
                }
            } else {
                if !secondary.isEmpty {
                    Text(secondary).font(.subheadline).foregroundStyle(Color.englishText)
                        .autoDirection(secondary)
                }
                if !primary.isEmpty {
                    Text(primary).font(.system(size: 23, weight: .semibold))
                        .autoDirection(primary)
                }
            }
            if let fix { FixView(text: fix, size: 16) }
        }
        .opacity(pending ? 0.8 : 1)
        .padding(12)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(isMe ? Color.blue.opacity(0.15) : Color(.secondarySystemBackground),
                    in: RoundedRectangle(cornerRadius: 16))
        .contentShape(.contextMenuPreview, RoundedRectangle(cornerRadius: 16))
    }
}

struct ParagraphView: View {
    let big: String
    let small: String
    let speaker: String?
    let pending: Bool
    let fontSize: Double
    let mineOnly: Bool
    var fix: String? = nil

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            if let speaker {
                Text(speaker).font(.caption).foregroundStyle(.blue)
            }
            if !big.isEmpty {
                Text(big).font(.system(size: fontSize, weight: .semibold))
                    .autoDirection(big)
            }
            if !mineOnly, !small.isEmpty {
                Text(small)
                    .font(.system(size: fontSize * 0.62))
                    .foregroundStyle(Color.englishText)
                    .autoDirection(small)
            }
            if !mineOnly, let fix { FixView(text: fix, size: fontSize * 0.62) }
            Divider().padding(.top, 6)
        }
        .opacity(pending ? 0.8 : 1)
    }
}

/// ChatGPT's correct, complete version of an English sentence.
struct FixView: View {
    let text: String
    let size: Double

    var body: some View {
        VStack(alignment: .leading, spacing: 1) {
            Text("✏️ 正确说法").font(.caption2).foregroundStyle(.green)
            Text(text).font(.system(size: size)).textSelection(.enabled)
        }
        .padding(.horizontal, 8).padding(.vertical, 4)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(Color.green.opacity(0.1), in: RoundedRectangle(cornerRadius: 6))
        .overlay(alignment: .leading) { Rectangle().fill(.green).frame(width: 3) }
    }
}

// MARK: - chat helpers

struct SuggestionPanel: View {
    let session: TalkSession
    private var speaker: Speaker { Speaker.shared }

    var body: some View {
        if session.suggestStatus != .idle || !session.suggestions.isEmpty {
            VStack(alignment: .leading, spacing: 6) {
                HStack(spacing: 6) {
                    Text("建议回答").font(.subheadline.bold())
                    Text("点一下朗读").font(.caption).foregroundStyle(.secondary)
                    Spacer()
                    statusView
                    Button { session.refreshSuggestions() } label: { Image(systemName: "arrow.clockwise") }
                        .disabled(session.suggestStatus == .thinking)
                }
                switch session.suggestStatus {
                case .notConnected:
                    Text("在设置（右上角齿轮）里连接 ChatGPT 后，对方说完会自动给出建议回答。")
                        .font(.footnote).foregroundStyle(.secondary)
                case .failed(let message):
                    Text(message).font(.footnote).foregroundStyle(.red)
                default:
                    ForEach(session.suggestions) { s in
                        Button { speaker.speak(s.say, lang: session.theirs) } label: {
                            VStack(alignment: .leading, spacing: 2) {
                                Text(s.say).font(.headline).foregroundStyle(.primary)
                                    .fixedSize(horizontal: false, vertical: true)
                                if !s.meaning.isEmpty {
                                    Text(s.meaning).font(.footnote).foregroundStyle(.secondary)
                                        .fixedSize(horizontal: false, vertical: true)
                                }
                            }
                            .multilineTextAlignment(.leading)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .padding(10)
                            .background(Color(.secondarySystemBackground), in: RoundedRectangle(cornerRadius: 12))
                            .overlay(RoundedRectangle(cornerRadius: 12)
                                .stroke(speaker.speakingText == s.say ? Color.blue : Color.clear, lineWidth: 2))
                        }
                        .buttonStyle(.plain)
                    }
                }
            }
            .padding(.horizontal)
            .padding(.vertical, 8)
            .background(.bar)
        }
    }

    @ViewBuilder private var statusView: some View {
        switch session.suggestStatus {
        case .thinking:
            ProgressView().controlSize(.small)
        case .done(let seconds):
            Text(String(format: "%.1fs", seconds)).font(.caption).foregroundStyle(.secondary)
        default:
            EmptyView()
        }
    }
}

struct PhraseBar: View {
    let session: TalkSession
    @Binding var suggestOn: Bool
    @Binding var autoSpeak: Bool

    var body: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                Toggle(isOn: $suggestOn) {
                    Label("建议", systemImage: suggestOn ? "lightbulb.fill" : "lightbulb.slash")
                }
                .toggleStyle(.button)
                .buttonStyle(.bordered)
                .tint(suggestOn ? Color.orange : Color.gray)
                .accessibilityLabel(suggestOn ? "关闭建议回答" : "开启建议回答")
                Toggle(isOn: $autoSpeak) {
                    Image(systemName: autoSpeak ? "speaker.wave.2.fill" : "speaker.slash")
                }
                .toggleStyle(.button)
                .buttonStyle(.bordered)
                .tint(autoSpeak ? Color.green : Color.gray)
                .accessibilityLabel(autoSpeak ? "关闭自动朗读" : "开启自动朗读")
                Divider().frame(height: 24)
                ForEach(0..<PhraseBook.count, id: \.self) { i in
                    if let say = PhraseBook.shared.say(i, session.theirs) {
                        Button(PhraseBook.shared.label(i, session.mine)) {
                            Speaker.shared.speak(say, lang: session.theirs)
                        }
                        .buttonStyle(.bordered)
                        .tint(Speaker.shared.speakingText == say ? Color.blue : Color.gray)
                    }
                }
            }
            .padding(.horizontal)
            .padding(.vertical, 6)
        }
        .background(.bar)
    }
}

extension Color {
    /// The other language's captions: a clear sky blue on dark backgrounds, a deep blue on light ones.
    static let englishText = Color(UIColor { traits in
        traits.userInterfaceStyle == .dark
            ? UIColor(red: 0.53, green: 0.80, blue: 1.00, alpha: 1)   // #87CCFF
            : UIColor(red: 0.07, green: 0.33, blue: 0.75, alpha: 1)   // #1254BF
    })
}

/// Right-aligns text written in a right-to-left script (Persian).
struct AutoDirection: ViewModifier {
    let rtl: Bool
    func body(content: Content) -> some View {
        content
            .multilineTextAlignment(rtl ? .trailing : .leading)
            .frame(maxWidth: .infinity, alignment: rtl ? .trailing : .leading)
    }
}

extension View {
    /// Right-aligns the view when `text` is written mostly in Arabic script (Persian).
    func autoDirection(_ text: String) -> some View {
        modifier(AutoDirection(rtl: isRightToLeft(text)))
    }
}

func isRightToLeft(_ text: String) -> Bool {
    var rtl = 0, ltr = 0
    for s in text.unicodeScalars {
        switch s.value {
        case 0x0590...0x08FF, 0xFB1D...0xFDFF, 0xFE70...0xFEFF: rtl += 1
        default: if s.properties.isAlphabetic { ltr += 1 }
        }
    }
    return rtl > ltr
}

/// Which meeting's minutes the sheet shows.
struct MinutesRef: Identifiable {
    let id: UUID
}
