import SwiftUI

/// Asks the project's page on GitHub, twice a day at most, whether there is a newer iPhone version. An app cannot install one by itself.
@MainActor @Observable final class Updates {
    struct Found: Equatable { let version: String; let notes: [String]; let page: URL }
    private(set) var found: Found?
    private(set) var said: String?
    static let releases = "https://api.github.com/repos/Velqoradevs/appy-music/releases?per_page=15"
    static var current: String { Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "0" }

    func glance(_ on: Bool) async {
        let looked = UserDefaults.standard.double(forKey: "looked")
        guard on, found == nil, !(0..<43_200).contains(Date.now.timeIntervalSince1970 - looked) else { return }
        if let new = try? await look(), new.version != UserDefaults.standard.string(forKey: "later") { found = new }
    }
    func check() async {
        said = "Looking…"
        do { found = try await look(); said = found == nil ? "You have the latest version." : nil } catch { said = error.localizedDescription }
    }
    func later() { UserDefaults.standard.set(found?.version, forKey: "later"); found = nil }

    private func look() async throws -> Found? {
        var request = URLRequest(url: try Web.url(Updates.releases))
        request.setValue("application/vnd.github+json", forHTTPHeaderField: "Accept")
        let (data, answer) = try await Web.session.data(for: request)
        guard (answer as? HTTPURLResponse)?.statusCode == 200 else { throw Failure("GitHub did not answer. Try again later.") }
        UserDefaults.standard.set(Date.now.timeIntervalSince1970, forKey: "looked")
        return Updates.pick(data, Updates.current)
    }

    /// The newest finished release with something for iPhone in it: one made only for another device is no update here.
    nonisolated static func pick(_ data: Data, _ current: String) -> Found? {
        var best: Found?
        for release in (try? JSONSerialization.jsonObject(with: data)) as? [JSON] ?? [] {
            if release["draft"] as? Bool == true || release["prerelease"] as? Bool == true { continue }
            guard let tag = release["tag_name"] as? String, let address = release["html_url"] as? String, address.hasPrefix("https://github.com/"), let page = URL(string: address) else { continue }
            let files = (release["assets"] as? [JSON] ?? []).compactMap { $0["name"] as? String }
            let version = tag.hasPrefix("v") ? String(tag.dropFirst()) : tag
            guard files.contains(where: { $0.hasSuffix("-iPhone.ipa") }), newer(version, best?.version ?? current) else { continue }
            best = Found(version: version, notes: notes(release["body"] as? String ?? ""), page: page)
        }
        return best
    }
    nonisolated static func newer(_ one: String, _ than: String) -> Bool { one.compare(than, options: .numeric) == .orderedDescending }
    /// What is new, in up to four plain lines.
    nonisolated static func notes(_ body: String) -> [String] {
        var out: [String] = []
        for line in body.components(separatedBy: .newlines) {
            let text = line.trimmingCharacters(in: .whitespaces)
            guard text.hasPrefix("- ") || text.hasPrefix("* ") else { continue }
            let clean = text.dropFirst(2).replacingOccurrences(of: "\\[([^\\]]*)\\]\\([^)]*\\)", with: "$1", options: .regularExpression).replacingOccurrences(of: "[*_`]", with: "", options: .regularExpression)
            if !clean.isEmpty { out.append(clean) }
            if out.count == 4 { break }
        }
        return out
    }
}

struct UpdateCard: View {
    let update: Updates.Found
    @Environment(Updates.self) private var updates
    @Environment(\.openURL) private var open
    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("Appy Music \(update.version) is out").font(.title3.bold())
            ForEach(update.notes, id: \.self) { Text("• " + $0).font(.subheadline).foregroundStyle(.secondary) }
            Text("Add it with Sideloadly or AltStore, as you did this one. Your music and playlists stay.").font(.footnote).foregroundStyle(.secondary)
            HStack {
                Button("See the Download") { open(update.page) }.buttonStyle(.borderedProminent)
                Button("Later") { updates.later() }.buttonStyle(.bordered)
            }.buttonBorderShape(.capsule)
        }.padding(20).frame(maxWidth: .infinity, alignment: .leading).background(.quaternary.opacity(0.5), in: .rect(cornerRadius: 22, style: .continuous)).padding(.horizontal, 20)
    }
}
