import SwiftUI
import UIKit

// MARK: - model

/// One line of a meeting, as sent for the minutes.
struct MeetingLine: Codable, Hashable {
    var speaker: String
    var text: String
    var translation: String
}

/// A saved meeting: what was said and the minutes ChatGPT wrote from it.
struct MeetingRecord: Codable, Identifiable, Hashable {
    var id = UUID()
    var date = Date()
    var topic = ""
    var mine = Lang.zh.rawValue
    var lines: [MeetingLine] = []
    var minutes = ""

    /// The minutes' own title (first "# " line), else the topic, else the date.
    var title: String {
        if let line = minutes.split(separator: "\n").first(where: { $0.hasPrefix("# ") }) {
            return String(line.dropFirst(2)).trimmingCharacters(in: .whitespaces)
        }
        if !topic.isEmpty { return topic }
        return "会议 \(date.formatted(date: .abbreviated, time: .shortened))"
    }

    /// Plain-text transcript, for sharing.
    var transcriptText: String {
        lines.map { l in
            var s = "【\(l.speaker)】\n\(l.text)"
            if !l.translation.isEmpty, l.translation != l.text { s += "\n\(l.translation)" }
            return s
        }.joined(separator: "\n\n")
    }
}

// MARK: - prompt

func minutesInstructions(mine: Lang) -> String {
    let name = mine.promptName
    return """
    You are a meeting secretary. You get the transcript of a meeting made by live speech recognition: \
    each line has a speaker label, what was said, and often a translation.
    Write the meeting minutes in \(name).
    Rules:
    - Use only what is in the transcript. Never invent attendees, numbers, dates, owners or decisions; \
    if something is unclear, say it is unclear.
    - Speech recognition makes small errors: infer the most likely meaning, and keep names, numbers, \
    dates and amounts exact.
    - Refer to people by the speaker labels in the transcript.
    - After an important term in another language, keep the original in brackets, e.g. 交货期（lead time）.
    - Use this Markdown structure, with every heading written in \(name):
      # <a short title that says what the meeting was about>
      a line with the date and the speakers
      ## Summary: 2-3 sentences
      ## Key points: grouped by topic, each topic a ### heading with bullets that note who said what
      ## Decisions: bullets, or one line saying none were recorded
      ## Action items: "- [ ] task — owner — deadline" (write that the owner or deadline was not stated \
    when it was not), or one line saying none were recorded
      ## Open questions: bullets; leave this section out when there are none
    - Be concise and concrete. Output only the minutes, nothing before or after them.
    """
}

func buildMinutesPrompt(_ r: MeetingRecord) -> String {
    var rows: [String] = []
    for l in r.lines {
        let text = l.text.split(whereSeparator: \.isWhitespace).joined(separator: " ")
        guard !text.isEmpty else { continue }
        var row = "[\(l.speaker)] \(text)"
        let trans = l.translation.split(whereSeparator: \.isWhitespace).joined(separator: " ")
        if !trans.isEmpty, trans != text { row += "\n    (\(trans))" }
        rows.append(row)
    }
    var transcript = rows.joined(separator: "\n")
    let limit = 150_000
    if transcript.count > limit {
        transcript = "[… the start of the meeting is cut …]\n" + String(transcript.suffix(limit))
    }
    var head: [String] = []
    if !r.topic.isEmpty { head.append("Meeting topic (given by the user): \(r.topic)") }
    head.append("Date: \(r.date.formatted(date: .long, time: .shortened))")
    return (head + ["", "Transcript:", transcript]).joined(separator: "\n")
}

// MARK: - store

/// Meetings kept on this iPhone (Documents/meetings.json). Minutes are written
/// here, so they keep generating and get saved even if the sheet is closed.
@MainActor
@Observable
final class MeetingStore {
    static let shared = MeetingStore()

    private(set) var records: [MeetingRecord] = []
    private(set) var generating: Set<UUID> = []
    private(set) var errors: [UUID: String] = [:]
    @ObservationIgnored private var tasks: [UUID: Task<Void, Never>] = [:]

    private let url = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
        .appendingPathComponent("meetings.json")

    init() {
        if let data = try? Data(contentsOf: url),
           let list = try? JSONDecoder().decode([MeetingRecord].self, from: data) {
            records = list
        }
    }

    func record(_ id: UUID) -> MeetingRecord? { records.first { $0.id == id } }

    func save(_ r: MeetingRecord) {
        if let i = records.firstIndex(where: { $0.id == r.id }) { records[i] = r } else { records.insert(r, at: 0) }
        write()
    }

    func delete(_ ids: [UUID]) {
        for id in ids { tasks[id]?.cancel() }
        records.removeAll { ids.contains($0.id) }
        write()
    }

    private func write() {
        if let data = try? JSONEncoder().encode(records) { try? data.write(to: url, options: .atomic) }
    }

    /// Ask ChatGPT for the minutes of a saved meeting, streaming them into the record.
    func generate(_ id: UUID) {
        guard var r = record(id) else { return }
        tasks[id]?.cancel()
        errors[id] = nil
        guard ChatGPTStore.connected else {
            errors[id] = "还没有连接 ChatGPT。请在设置（右上角齿轮）里连接后再试。"
            return
        }
        r.minutes = ""
        save(r)
        generating.insert(id)
        let mine = Lang(rawValue: r.mine) ?? .zh
        let instructions = minutesInstructions(mine: mine)
        let prompt = buildMinutesPrompt(r)
        let model = UserDefaults.standard.string(forKey: Prefs.chatgptModel).flatMap { $0.isEmpty ? nil : $0 } ?? "gpt-6-luna"
        tasks[id] = Task { [weak self] in
            var out = ""
            var lastShown = Date.distantPast
            do {
                for try await delta in ChatGPTClient.streamText(model: model, instructions: instructions, userText: prompt) {
                    out += delta
                    if Date().timeIntervalSince(lastShown) > 0.25 {
                        lastShown = Date()
                        self?.update(id, minutes: out, persist: false)
                    }
                }
                if out.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                    self?.errors[id] = "ChatGPT 没有返回内容，请再试一次。"
                }
            } catch {
                if !Task.isCancelled { self?.errors[id] = friendlyChatGPTError(error) }
            }
            self?.update(id, minutes: out, persist: true)
            self?.generating.remove(id)
            self?.tasks[id] = nil
        }
    }

    private func update(_ id: UUID, minutes: String, persist: Bool) {
        guard let i = records.firstIndex(where: { $0.id == id }) else { return }
        records[i].minutes = minutes
        if persist { write() }
    }
}

// MARK: - views

/// Minutes of one meeting, with its transcript, copy, share and regenerate.
struct MinutesView: View {
    let id: UUID
    @State private var store = MeetingStore.shared
    @State private var showTranscript = false

    var body: some View {
        Group {
            if let r = store.record(id) {
                content(r)
            } else {
                ContentUnavailableView("这条会议记录已删除", systemImage: "trash")
            }
        }
        .navigationTitle("会议纪要")
        .navigationBarTitleDisplayMode(.inline)
    }

    private func content(_ r: MeetingRecord) -> some View {
        let busy = store.generating.contains(id)
        return VStack(spacing: 0) {
            Picker("显示", selection: $showTranscript) {
                Text("纪要").tag(false)
                Text("原文记录（\(r.lines.count) 段）").tag(true)
            }
            .pickerStyle(.segmented)
            .padding()

            ScrollView {
                VStack(alignment: .leading, spacing: 10) {
                    if showTranscript {
                        ForEach(Array(r.lines.enumerated()), id: \.offset) { _, l in
                            VStack(alignment: .leading, spacing: 2) {
                                Text(l.speaker).font(.caption).foregroundStyle(.blue)
                                Text(l.text).foregroundStyle(Color.englishText)
                                if !l.translation.isEmpty, l.translation != l.text {
                                    Text(l.translation).foregroundStyle(.secondary)
                                }
                            }
                        }
                    } else {
                        if let err = store.errors[id] {
                            Text(err).foregroundStyle(.red)
                        }
                        if r.minutes.isEmpty && busy {
                            HStack(spacing: 8) {
                                ProgressView()
                                Text("ChatGPT 正在整理会议纪要…").foregroundStyle(.secondary)
                            }
                        } else {
                            MarkdownBlocks(text: r.minutes)
                        }
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.horizontal)
                .padding(.bottom)
                .textSelection(.enabled)
            }

            HStack(spacing: 10) {
                Button { store.generate(id) } label: {
                    Label(r.minutes.isEmpty ? "生成纪要" : "重新生成", systemImage: "arrow.clockwise")
                }
                .disabled(busy || r.lines.isEmpty)
                Spacer()
                Button { UIPasteboard.general.string = r.minutes } label: { Label("复制", systemImage: "doc.on.doc") }
                    .disabled(busy || r.minutes.isEmpty)
                ShareLink(item: shareText(r)) { Label("分享", systemImage: "square.and.arrow.up") }
                    .disabled(busy)
            }
            .buttonStyle(.bordered)
            .padding()
            .background(.bar)
        }
    }

    private func shareText(_ r: MeetingRecord) -> String {
        var parts: [String] = []
        if !r.minutes.isEmpty { parts.append(r.minutes) }
        parts.append("———— 原文记录 ————\n\n" + r.transcriptText)
        return parts.joined(separator: "\n\n")
    }
}

/// The minutes sheet opened from the meeting bar.
struct MinutesSheet: View {
    let id: UUID
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            MinutesView(id: id)
                .toolbar {
                    ToolbarItem(placement: .confirmationAction) { Button("完成") { dismiss() } }
                }
        }
    }
}

/// All saved meetings, newest first.
struct MeetingListView: View {
    @State private var store = MeetingStore.shared
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            Group {
                if store.records.isEmpty {
                    ContentUnavailableView("还没有会议记录", systemImage: "doc.text",
                                           description: Text("在「会议演讲」里录音后，点「纪要」生成。"))
                } else {
                    List {
                        ForEach(store.records) { r in
                            NavigationLink(value: r.id) {
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(r.title).lineLimit(1)
                                    Text("\(r.date.formatted(date: .abbreviated, time: .shortened)) · \(r.lines.count) 段")
                                        .font(.caption).foregroundStyle(.secondary)
                                }
                            }
                        }
                        .onDelete { offsets in store.delete(offsets.map { store.records[$0].id }) }
                    }
                }
            }
            .navigationDestination(for: UUID.self) { MinutesView(id: $0) }
            .navigationTitle("会议记录")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) { Button("完成") { dismiss() } }
            }
        }
    }
}

/// Just enough Markdown for minutes: headings, bullets, checkboxes, bold.
struct MarkdownBlocks: View {
    let text: String

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            ForEach(Array(text.components(separatedBy: "\n").enumerated()), id: \.offset) { _, raw in
                line(raw)
            }
        }
    }

    @ViewBuilder private func line(_ raw: String) -> some View {
        let s = raw.trimmingCharacters(in: .whitespaces)
        if s.isEmpty {
            EmptyView()
        } else if s.hasPrefix("### ") {
            inline(String(s.dropFirst(4))).font(.headline).padding(.top, 4)
        } else if s.hasPrefix("## ") {
            inline(String(s.dropFirst(3))).font(.title3.bold()).padding(.top, 10)
        } else if s.hasPrefix("# ") {
            inline(String(s.dropFirst(2))).font(.title2.bold())
        } else if let rest = strip(s, ["- [ ] ", "* [ ] "]) {
            row(Image(systemName: "square"), rest)
        } else if let rest = strip(s, ["- [x] ", "* [x] "]) {
            row(Image(systemName: "checkmark.square"), rest)
        } else if let rest = strip(s, ["- ", "* ", "• "]) {
            row(Text("•"), rest).padding(.leading, raw.hasPrefix("  ") ? 16 : 0)
        } else {
            inline(s)
        }
    }

    private func strip(_ s: String, _ prefixes: [String]) -> String? {
        for p in prefixes where s.lowercased().hasPrefix(p) { return String(s.dropFirst(p.count)) }
        return nil
    }

    private func row(_ mark: some View, _ rest: String) -> some View {
        HStack(alignment: .firstTextBaseline, spacing: 6) {
            mark.foregroundStyle(.secondary)
            inline(rest)
        }
    }

    private func inline(_ s: String) -> Text {
        Text(LocalizedStringKey(s))
    }
}
