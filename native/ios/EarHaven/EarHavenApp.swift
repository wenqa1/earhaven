import AVFAudio
import SwiftUI

@main
struct EarHavenApp: App {
    private let playbackSetupMessage: String?

    init() {
        do {
            try AVAudioSession.sharedInstance().setCategory(.playback, mode: .default)
            playbackSetupMessage = nil
        } catch {
            playbackSetupMessage = "后台音频暂不可用，请重新打开应用。"
        }
    }

    var body: some Scene {
        WindowGroup {
            ContentView(playbackSetupMessage: playbackSetupMessage)
        }
    }
}
