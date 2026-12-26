import SwiftUI

struct Customise: View {
    @Environment(Store.self) private var store
    @Environment(Player.self) private var player
    @Environment(Analyzer.self) private var analyzer
    @Environment(\.dismiss) private var dismiss
    @Environment(Account.self) private var account
    @State private var cached = 0
    @State private var signing = false
    @Environment(Updates.self) private var updates

    static let icons = [("", "Oil Lens"), ("OilCalm", "Still Oil"), ("Classic", "Inverted"), ("Red", "Red"), ("Midnight", "Midnight"), ("Gold", "Gold"),
                        ("Prism", "Prism"), ("Ocean", "Ocean"), ("Lime", "Lime"), ("Glass", "Glass"), ("Smoke", "Smoked Glass"), ("Mono", "Mono")]

    var body: some View {
        @Bindable var store = store
        NavigationStack {
            Form {
                Section {
                    Toggle("Local Music Only", isOn: Binding(get: { !store.settings.online }, set: { store.settings.online = !$0 }))
                } footer: { Text("Plays just the songs on this iPhone, and the app contacts nothing.") }
                if store.settings.online { Section {
                    if account.signedIn { LabeledContent("YouTube Music", value: "Signed in"); Button("Sign Out", role: .destructive) { account.signOut() } }
                    else { Button("Sign In with Google", systemImage: "person.crop.circle") { signing = true } }
                } header: { Text("YouTube Music") } footer: { Text("For your playlists and home feed, and for songs YouTube will not play signed out. YouTube is reached unofficially and could limit an account that signs in here, so a spare one is safer.") } }
                Section("Automix") {
                    Toggle(isOn: $store.settings.automix) { VStack(alignment: .leading) { Text("Automix"); Text("Lines up the beat and blends one song into the next").font(.footnote).foregroundStyle(.secondary) } }
                    if store.settings.automix { Picker("Length of a Mix", selection: $store.settings.phraseBars) { Text("Automatic").tag(0); Text("8 bars").tag(8); Text("16 bars").tag(16) } }
                    slider("Crossfade", $store.settings.crossfade, 0...12, store.settings.crossfade < 0.5 ? "Off" : "\(Int(store.settings.crossfade.rounded())) s")
                    Toggle("Even Loudness", isOn: $store.settings.normalize)
                    Toggle("Autoplay Similar Songs", isOn: $store.settings.autoplay)
                    LabeledContent("Songs Measured", value: "\(analyzer.measuredCount)")
                }
                Section("Sound") {
                    slider("Speed", $store.settings.speed, 0.5...2, String(format: "%.2f×", store.settings.speed), rest: 1)
                    slider("Pitch", $store.settings.pitch, -6...6, String(format: "%+.1f", store.settings.pitch), rest: 0)
                    slider("Balance", $store.settings.balance, -1...1, store.settings.balance == 0 ? "Centre" : String(format: "%@ %.0f%%", store.settings.balance < 0 ? "Left" : "Right", abs(store.settings.balance) * 100), rest: 0)
                    slider("Karaoke", $store.settings.karaoke, 0...1, store.settings.karaoke == 0 ? "Off" : String(format: "%.0f%%", store.settings.karaoke * 100), rest: 0)
                    Toggle("Mono", isOn: $store.settings.mono)
                    Toggle("Equaliser", isOn: $store.settings.equalizer)
                    if store.settings.equalizer { ForEach(0..<5, id: \.self) { i in slider(["60 Hz", "230 Hz", "910 Hz", "3.6 kHz", "14 kHz"][i], $store.settings.bands[i], -12...12, String(format: "%+.0f dB", store.settings.bands[i]), rest: 0) } }
                }
                Section("Look") {
                    Picker("Theme", selection: $store.settings.theme) { Text("Automatic").tag(0); Text("Light").tag(1); Text("Dark").tag(2) }
                    HStack { Text("Colour"); Spacer(); ForEach(Settings.accents.indices, id: \.self) { i in
                        Button { store.settings.accent = i } label: { Circle().fill(Settings.accents[i].1).frame(width: 26).overlay { if store.settings.accent == i { Image(systemName: "checkmark").font(.caption.bold()).foregroundStyle(.white) } } }.buttonStyle(.plain).accessibilityLabel(Settings.accents[i].0)
                    } }
                    Picker("Behind the Player", selection: $store.settings.backdrop) { Text("Blurred Cover").tag(0); Text("Its Colour").tag(1); Text("Black").tag(2) }
                }
                Section {
                    Toggle("Liquid Glass Buttons", isOn: $store.settings.glass)
                    Toggle("Moving Background", isOn: $store.settings.movingBackdrop)
                    Toggle("Word by Word Lyrics", isOn: $store.settings.wordLyrics)
                    Toggle("Blurred Lyrics", isOn: $store.settings.lyricBlur)
                    Toggle("Cover Shrinks When Paused", isOn: $store.settings.coverPulse)
                } header: { Text("Heavy Effects") } footer: { Text("Switch off what an older iPhone or its battery does not like.") }
                Section("App Icon") {
                    LazyVGrid(columns: Array(repeating: GridItem(.flexible()), count: 4), spacing: 14) {
                        ForEach(Customise.icons, id: \.0) { icon in
                            Button { choose(icon.0) } label: {
                                VStack(spacing: 5) {
                                    Image("Preview" + (icon.0.isEmpty ? "Oil" : icon.0)).resizable().scaledToFit().clipShape(.rect(cornerRadius: 14, style: .continuous))
                                        .overlay { if store.settings.icon == icon.0 { RoundedRectangle(cornerRadius: 14, style: .continuous).stroke(.tint, lineWidth: 3) } }
                                    Text(icon.1).font(.caption2).lineLimit(1).minimumScaleFactor(0.7)
                                }
                            }.buttonStyle(.plain)
                        }
                    }.padding(.vertical, 6)
                }
                Section {
                    Toggle("Internet Archive", isOn: $store.settings.archive)
                    ForEach(store.settings.servers) { server in LabeledContent(server.name, value: URL(string: server.url)?.host() ?? "") }
                        .onDelete { gone in gone.forEach { Secrets.set("server-" + store.settings.servers[$0].id, nil) }; store.settings.servers.remove(atOffsets: gone) }
                    NavigationLink("Add Navidrome or Subsonic") { AddServer() }
                } header: { Text("Lossless Sources") } footer: { Text("Free concert recordings in FLAC, and your own music server.") }
                Section("Streaming") {
                    Toggle("High Quality", isOn: $store.settings.highQuality)
                    Picker("Keep up to", selection: $store.settings.cacheMB) { ForEach([300, 800, 2000, 5000], id: \.self) { Text($0 < 1000 ? "\($0) MB" : "\($0 / 1000) GB").tag($0) } }
                    Button("Clear \(cached.formatted(.byteCount(style: .file)))") { player.fetcherClear(); cached = Fetcher.cachedBytes }
                }
                Section {
                    Toggle("Tell Me About Updates", isOn: $store.settings.updates)
                    if let found = updates.found { Link("Version \(found.version) is out", destination: found.page) }
                    else { Button("Check for Updates") { Task { await updates.check() } } }
                    if let said = updates.said { Text(said).foregroundStyle(.secondary) }
                } footer: { Text("Asks Appy Music's page on GitHub twice a day at most. Not while Local Music Only is on.") }.disabled(!store.settings.online)
                Section { Link("Website and Source Code", destination: URL(string: "https://github.com/Velqoradevs/appy-music")!); LabeledContent("Version", value: Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "") }
            }
            .navigationTitle("Customise").navigationBarTitleDisplayMode(.inline)
            .toolbar { Button("Done") { dismiss() }.fontWeight(.semibold) }
            .onChange(of: store.settings) { _, _ in player.applySound() }
            .task { cached = Fetcher.cachedBytes }
            .sheet(isPresented: $signing) { SignIn() }
        }
    }

    private func slider(_ name: String, _ value: Binding<Double>, _ range: ClosedRange<Double>, _ shown: String, rest: Double? = nil) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            HStack { Text(name); Spacer(); Text(shown).foregroundStyle(.secondary).monospacedDigit() }
                .onTapGesture(count: 2) { if let rest { value.wrappedValue = rest } }
            // Snaps to its resting place, so "none" is easy to find again.
            Slider(value: Binding(get: { value.wrappedValue }, set: { new in value.wrappedValue = rest.map { abs(new - $0) < (range.upperBound - range.lowerBound) * 0.02 ? $0 : new } ?? new }), in: range).accessibilityLabel(name)
        }
    }

    private func choose(_ icon: String) {
        store.settings.icon = icon
        UIApplication.shared.setAlternateIconName(icon.isEmpty ? nil : "Icon" + icon) { error in if let error { log.error("Icon: \(error.localizedDescription, privacy: .public)") } }
    }
}

struct AddServer: View {
    @Environment(Store.self) private var store
    @Environment(\.dismiss) private var dismiss
    @State private var url = "https://"
    @State private var user = ""
    @State private var password = ""
    @State private var problem: String?
    @State private var busy = false
    var body: some View {
        Form {
            Section {
                TextField("Address", text: $url).keyboardType(.URL)
                TextField("User Name", text: $user)
                SecureField("Password", text: $password)
            } footer: { Text(problem ?? "The password is kept in the iPhone's keychain and is never sent as it is.").foregroundStyle(problem == nil ? AnyShapeStyle(.secondary) : AnyShapeStyle(.red)) }
            Button(busy ? "Connecting…" : "Connect") {
                let server = Server(name: URL(string: url)?.host() ?? "My Server", url: url.trimmingCharacters(in: .whitespaces), user: user)
                Secrets.set("server-" + server.id, password)
                busy = true
                Task {
                    do { try await Subsonic.test(server); store.settings.servers.append(server); dismiss() }
                    catch { Secrets.set("server-" + server.id, nil); problem = error.localizedDescription }
                    busy = false
                }
            }.disabled(busy || user.isEmpty)
        }.textInputAutocapitalization(.never).autocorrectionDisabled().navigationTitle("Music Server")
    }
}

extension Player { func fetcherClear() { fetcher.clear(except: queue.map(\.song)) } }
