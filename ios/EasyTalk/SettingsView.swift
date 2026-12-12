import SwiftUI

struct SettingsView: View {
    @Environment(\.dismiss) private var dismiss
    @State private var sonioxKey = Keychain.get(Keychain.sonioxAccount) ?? ""
    @AppStorage(Prefs.scene) private var scene = TalkScene.work.rawValue
    @AppStorage(Prefs.topic) private var topic = ""
    @AppStorage(Prefs.terms) private var terms = ""
    @AppStorage(Prefs.chatgptModel) private var chatgptModel = ""
    @AppStorage(Prefs.suggestEnabled) private var suggestOn = true
    @AppStorage(Prefs.polishEnabled) private var polishOn = true
    @AppStorage(Prefs.correctEnabled) private var correctOn = true
    @AppStorage(Prefs.autoMinutes) private var autoMinutes = true
    @AppStorage(LangPrefs.mineKey) private var myLang = Lang.zh.rawValue
    @AppStorage(LangPrefs.theirsKey) private var theirLang = Lang.en.rawValue
    @State private var enabledCodes = LangPrefs.enabledCodes
    @AppStorage(Prefs.chatgptModels) private var modelsCSV = ""
    @State private var chatgpt = ChatGPTStore.load()
    @State private var connecting = false
    @State private var chatgptMessage: String?
    @State private var auth = ChatGPTAuth()

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    SecureField("粘贴 Soniox API Key", text: $sonioxKey)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                } header: {
                    Text("Soniox")
                } footer: {
                    Text(sonioxKey.isEmpty ? "还没有填写。" : "已填写（\(sonioxKey.count) 个字符）。只保存在这台 iPhone 的钥匙串里。")
                }

                Section {
                    Picker("我的语言", selection: $myLang) {
                        ForEach(pickable) { Text($0.title).tag($0.rawValue) }
                    }
                    Picker("对方的语言", selection: $theirLang) {
                        ForEach(pickable) { Text($0.title).tag($0.rawValue) }
                    }
                    NavigationLink {
                        LanguageListView(enabled: $enabledCodes, locked: [myLang, theirLang])
                    } label: {
                        LabeledContent("管理语言", value: "\(enabledCodes.union([myLang, theirLang]).count) 种")
                    }
                } header: {
                    Text("语言")
                } footer: {
                    Text("对方说的话翻译成我的语言；我说的话翻译成对方的语言，并可以自动朗读。普通话和粤语不能互相搭配（语音识别把两者都当作中文）。粤语朗读用 iPhone 自带的粤语声音。")
                }
                .onChange(of: myLang) { old, new in
                    if let a = Lang(rawValue: new), let b = Lang(rawValue: theirLang), !a.canPair(with: b) {
                        theirLang = old
                    }
                }
                .onChange(of: theirLang) { old, new in
                    if let a = Lang(rawValue: new), let b = Lang(rawValue: myLang), !a.canPair(with: b) {
                        myLang = old
                    }
                }

                Section {
                    if let rec = chatgpt, rec.hasTokens, rec.planGranted {
                        Toggle("建议回答", isOn: $suggestOn)
                        Toggle("精修翻译", isOn: $polishOn)
                        Toggle("英文纠错（显示正确完整的说法）", isOn: $correctOn)
                        LabeledContent("已连接", value: rec.email ?? "ChatGPT")
                        Picker("模型", selection: $chatgptModel) {
                            ForEach(models, id: \.self) { Text($0).tag($0) }
                        }
                        Button("断开连接", role: .destructive) {
                            ChatGPTStore.signOut()
                            chatgpt = ChatGPTStore.load()
                            chatgptMessage = nil
                        }
                    } else {
                        Button {
                            Task { await connect() }
                        } label: {
                            HStack {
                                Text("连接 ChatGPT")
                                if connecting { Spacer(); ProgressView() }
                            }
                        }
                        .disabled(connecting)
                    }
                } header: {
                    Text("ChatGPT（建议回答）")
                } footer: {
                    Text(chatgptMessage ?? "精修翻译：每句话说完后，用 ChatGPT 重新翻译成通顺的中文，替换实时翻译。用你自己的 ChatGPT Plus 套餐生成建议回答和精修翻译。登录时请允许「Use your ChatGPT plan」。登录凭据只保存在这台 iPhone。")
                }

                Section("对话场景") {
                    Picker("场景", selection: $scene) {
                        ForEach(TalkScene.allCases) { Text($0.title).tag($0.rawValue) }
                    }
                }

                Section {
                    TextField("主题（可选），例如：Q3 sales review", text: $topic)
                    Toggle("停止后自动生成会议纪要", isOn: $autoMinutes)
                } header: {
                    Text("会议演讲")
                } footer: {
                    Text("纪要由 ChatGPT 根据录音整理：要点、决定、待办。长按一段发言可以给发言人改名。")
                }

                Section {
                    TextEditor(text: $terms)
                        .font(.system(.body, design: .monospaced))
                        .frame(minHeight: 160)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                } header: {
                    Text("词表（\(parseTerms(terms).terms.count) 个）")
                } footer: {
                    Text("每行一个常用词或易错说法，例如 due on Monday；写成「OHIP = 安省医保」还能指定翻译。下次点「开始」时生效。")
                }
            }
            .navigationTitle("设置")
            .onAppear(perform: ensureModel)
            .task { await refreshModels() }
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("完成") {
                        Keychain.set(Keychain.sonioxAccount,
                                     sonioxKey.trimmingCharacters(in: .whitespacesAndNewlines))
                        dismiss()
                    }
                }
            }
        }
    }

    private var pickable: [Lang] {
        let on = enabledCodes.union([myLang, theirLang])
        return Lang.all.filter { on.contains($0.rawValue) }
    }

    private var models: [String] {
        let list = modelsCSV.split(separator: ",").map(String.init)
        if chatgptModel.isEmpty || list.contains(chatgptModel) { return list }
        return [chatgptModel] + list
    }

    private func ensureModel() {
        if chatgptModel.isEmpty, let first = models.first { chatgptModel = first }
    }

    /// The plan's model list changes as OpenAI adds models: fetch it each time
    /// Settings opens, so new ones show up without signing in again.
    private func refreshModels() async {
        guard ChatGPTStore.connected,
              let list = try? await ChatGPTClient.listModels(), !list.isEmpty else { return }
        modelsCSV = list.joined(separator: ",")
        ensureModel()
    }

    private func connect() async {
        connecting = true
        chatgptMessage = nil
        defer { connecting = false }
        do {
            _ = try await auth.signIn()
            chatgpt = ChatGPTStore.load()
            let list = (try? await ChatGPTClient.listModels()) ?? []
            if !list.isEmpty { modelsCSV = list.joined(separator: ",") }
            if chatgptModel.isEmpty || !list.contains(chatgptModel) {
                chatgptModel = list.first(where: { $0 == "gpt-6-luna" })
                    ?? list.first(where: { $0.contains("luna") }) ?? list.first ?? "gpt-6-luna"
            }
            chatgptMessage = "已连接 ChatGPT。对方说完一轮后，会自动给出建议回答。"
        } catch {
            chatgpt = ChatGPTStore.load()
            chatgptMessage = "连接失败：\(error.localizedDescription)"
        }
    }
}

/// 设置 → 管理语言: switch languages on or off for the language pickers.
struct LanguageListView: View {
    @Binding var enabled: Set<String>
    let locked: [String]
    @State private var query = ""

    private var shown: [Lang] {
        let q = query.trimmingCharacters(in: .whitespaces).lowercased()
        guard !q.isEmpty else { return Lang.all }
        return Lang.all.filter {
            $0.title.contains(q) || $0.info.en.lowercased().contains(q) || $0.rawValue == q
        }
    }

    var body: some View {
        List {
            Section {
                ForEach(shown) { lang in
                    Toggle(isOn: Binding(
                        get: { enabled.contains(lang.rawValue) || locked.contains(lang.rawValue) },
                        set: { on in
                            if on { enabled.insert(lang.rawValue) } else { enabled.remove(lang.rawValue) }
                            LangPrefs.enabledCodes = enabled
                        }
                    )) {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(lang.title)
                            Text(lang.info.en).font(.caption).foregroundStyle(.secondary)
                        }
                    }
                    .disabled(locked.contains(lang.rawValue))
                }
            } footer: {
                Text("打开的语言会出现在「我的语言」「对方的语言」里。正在使用的两种语言不能关闭。新语言的快捷短语会在第一次使用时由 ChatGPT 自动翻译生成。")
            }
        }
        .searchable(text: $query, prompt: "搜索语言")
        .navigationTitle("管理语言")
    }
}
