import SwiftUI
import UIKit

struct ContentView: View {
    let playbackSetupMessage: String?

    var body: some View {
        VStack(spacing: 12) {
            Image(systemName: "waveform")
                .font(.system(size: 34, weight: .regular))
                .accessibilityHidden(true)

            Text("静听")
                .font(.title2.weight(.semibold))
                .accessibilityIdentifier("home.brand")

            if let playbackSetupMessage {
                Text(playbackSetupMessage)
                    .font(.footnote)
                    .multilineTextAlignment(.center)
                    .accessibilityIdentifier("home.playback-setup-error")
            }
        }
        .padding()
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Color(uiColor: .systemBackground))
    }
}