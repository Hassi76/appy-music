import AVFoundation
import SwiftUI

@main struct AppyMusicApp: App {
    @State private var app = AppModel.shared
    @Environment(\.scenePhase) private var phase

    var body: some Scene {
        WindowGroup {
            Root()
                .environment(app.store).environment(app.library).environment(app.player).environment(app.fetcher).environment(app.analyzer)
                .tint(app.store.settings.tint)
                .preferredColorScheme([nil, .light, .dark][app.store.settings.theme])
                .task { await app.begin() }
                .onOpenURL { url in Task { await app.library.take([url]) } }
        }
        .onChange(of: phase) { _, now in
            if now == .active { Task { await app.library.scan() } } else { app.player.keepPlace(); app.store.save() }
        }
    }
}

@MainActor final class AppModel {
    static let shared = AppModel()
    let store = Store(), library = Library(), analyzer = Analyzer()
    let fetcher: Fetcher, player: Player
    let lyrics = LyricsFinder()

    private init() {
        fetcher = Fetcher(store: store)
        player = Player(store: store, library: library, analyzer: analyzer, fetcher: fetcher)
    }

    func begin() async {
        #if targetEnvironment(simulator)
        // The tests hand over songs this way; a real phone has the Files app.
        if let seed = ProcessInfo.processInfo.environment["APPY_SEED"],
           let files = try? FileManager.default.contentsOfDirectory(at: URL(filePath: seed), includingPropertiesForKeys: nil) {
            await library.take(files.filter { Library.kinds.contains($0.pathExtension) })
        }
        #endif
        await library.scan()
    }
}
