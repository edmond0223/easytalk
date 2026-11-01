import SwiftUI
import UIKit

/// A caption the user wants to ask ChatGPT about.
struct AskItem: Identifiable {
    let id = UUID()
    let original: String
    let translation: String
    let context: [String]      // earlier lines, "THEM: …" / "ME: …"
    let setting: String
    let mine: Lang
}

private struct QA: Identifiable {
    let id = UUID()
    let question: String
    var answer: String
    var failed = false
}

/// Sheet where ChatGPT answers or explains one caption, in my language, with follow-ups.
struct AskView: View {
    let item: AskItem
    @Environment(\.dismiss) private var dismiss
    @State private var turns: [QA] = []
    @State private var followUp = ""
    @State private var task: Task<Void, Never>?
    @FocusState private var typing: Bool

    private var busy: Bool { task != nil }

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                ScrollViewReader { proxy in
                    ScrollView {
                        VStack(alignment: .leading, spacing: 14) {
                            quoted
                            ForEach(turns) { qa in
                                if qa.id != turns.first?.id {
                                    Text(qa.question)
                                        .font(.callout)
                                        .padding(10)
                                        .frame(maxWidth: .infinity, alignment: .trailing)
                                        .background(Color.blue.opacity(0.12), in: RoundedRectangle(cornerRadius: 12))
                                }
                                answerView(qa)
                            }
                            Color.clear.frame(height: 1).id("end")
                        }
                        .padding()
                    }
                    .onChange(of: turns.last?.answer) { proxy.scrollTo("end", anchor: .bottom) }
                }
                inputBar
            }
            .navigationTitle("询问 ChatGPT")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) { Button("完成") { dismiss() } }
            }
            .onAppear {
                if turns.isEmpty { ask(nil) }
            }
            .onDisappear { task?.cancel() }
        }
    }

    private var quoted: some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(item.original).font(.headline).foregroundStyle(Color.englishText)
            if !item.translation.isEmpty, item.translation != item.original {
                Text(item.translation).font(.subheadline).foregroundStyle(.secondary)
            }
        }
        .padding(12)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(Color(.secondarySystemBackground), in: RoundedRectangle(cornerRadius: 14))
        .textSelection(.enabled)
    }

    @ViewBuilder private func answerView(_ qa: QA) -> some View {
        if qa.answer.isEmpty && !qa.failed {
            HStack(spacing: 8) {
                ProgressView()
                Text("ChatGPT 正在回答…").foregroundStyle(.secondary)
            }
        } else {
            VStack(alignment: .leading, spacing: 8) {
                Text(LocalizedStringKey(qa.answer))
                    .foregroundStyle(qa.failed ? Color.red : Color.primary)
                    .textSelection(.enabled)
                if !qa.failed, !busy || qa.id != turns.last?.id {
                    HStack(spacing: 12) {
                        Button { UIPasteboard.general.string = qa.answer } label: {
                            Label("复制", systemImage: "doc.on.doc")
                        }
                        Button { Speaker.shared.speak(plain(qa.answer), lang: item.mine) } label: {
                            Label("朗读", systemImage: "speaker.wave.2")
                        }
                    }
                    .font(.footnote)
                    .buttonStyle(.bordered)
                }
            }
        }
    }

    private var inputBar: some View {
        HStack(spacing: 8) {
            TextField("继续问…", text: $followUp, axis: .vertical)
                .lineLimit(1...4)
                .textFieldStyle(.roundedBorder)
                .focused($typing)
                .submitLabel(.send)
                .onSubmit(send)
            Button(action: send) { Image(systemName: "arrow.up.circle.fill").font(.title2) }
                .disabled(busy || followUp.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
        }
        .padding()
        .background(.bar)
    }

    private func send() {
        let q = followUp.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !q.isEmpty, !busy else { return }
        followUp = ""
        ask(q)
    }

    /// Markdown-free text for reading aloud.
    private func plain(_ s: String) -> String {
        s.replacingOccurrences(of: "[*#`_>]", with: "", options: .regularExpression)
    }

    private func ask(_ followUpQuestion: String?) {
        guard ChatGPTStore.connected else {
            turns.append(QA(question: followUpQuestion ?? item.original,
                            answer: "还没有连接 ChatGPT。请在设置（右上角齿轮）里连接后再试。", failed: true))
            return
        }
        let instructions = """
        You help a newcomer living in Canada whose native language is \(item.mine.promptName). \
        They are in a live conversation and long-pressed one line of it to ask you about it.
        - Reply in \(item.mine.promptName).
        - If the line is a question, answer it directly and helpfully (what something is, how it is used, what they could say). \
        If it is a statement, explain what it means and anything they should know or do.
        - Explain local Canadian context (places, products, services, customs) when useful.
        - Be concise: a short answer first, then at most a few short points. Plain language, light Markdown only.
        """
        var prompt = "Setting: \(item.setting)\n"
        if !item.context.isEmpty {
            prompt += "\nEarlier in the conversation (THEM = the other person, ME = the user):\n"
                + item.context.joined(separator: "\n") + "\n"
        }
        prompt += "\nThe line they asked about:\n\(item.original)"
        if !item.translation.isEmpty, item.translation != item.original {
            prompt += "\n(translation: \(item.translation))"
        }
        for qa in turns where !qa.failed {
            prompt += "\n\nUser: \(qa.question)\nYou: \(qa.answer)"
        }
        if let f = followUpQuestion { prompt += "\n\nUser follow-up: \(f)" }

        turns.append(QA(question: followUpQuestion ?? item.original, answer: ""))
        let index = turns.count - 1
        let model = UserDefaults.standard.string(forKey: Prefs.chatgptModel).flatMap { $0.isEmpty ? nil : $0 } ?? "gpt-6-luna"
        task = Task {
            do {
                for try await delta in ChatGPTClient.streamText(model: model, instructions: instructions, userText: prompt) {
                    turns[index].answer += delta
                }
                if turns[index].answer.isEmpty {
                    turns[index].answer = "ChatGPT 没有返回内容，请再试一次。"
                    turns[index].failed = true
                }
            } catch {
                if !Task.isCancelled {
                    turns[index].answer = friendlyChatGPTError(error)
                    turns[index].failed = true
                }
            }
            task = nil
        }
    }
}
