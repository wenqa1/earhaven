import SwiftUI

private func listeningGainValue(_ percent: Int, locale: Locale) -> String {
    (Double(percent) / 100).formatted(.percent.precision(.fractionLength(0)).locale(locale))
}

/// Settings and every player surface present the same editor backed by the same Playback instance.
@MainActor
struct ListeningGainButton: View {
    private let iconOnly: Bool
    @EnvironmentObject private var playback: Playback
    @Environment(\.locale) private var locale
    @State private var showing = false

    init(iconOnly: Bool = false) { self.iconOnly = iconOnly }

    var body: some View {
        let gain = playback.listeningGain.percent
        let symbol = gain == 0 ? "speaker.slash" : "speaker.wave.2"
        let value = listeningGainValue(gain, locale: locale)
        Button { showing = true } label: {
            if iconOnly {
                Image(systemName: symbol).frame(width: 46, height: 46)
                    .contentShape(Rectangle())
            } else {
                ViewThatFits(in: .horizontal) {
                    HStack(spacing: 8) {
                        Label("listeningGain.title", systemImage: symbol)
                        Text(verbatim: value).monospacedDigit().foregroundStyle(.secondary)
                    }
                    VStack(alignment: .leading, spacing: 4) {
                        Label("listeningGain.title", systemImage: symbol)
                        Text(verbatim: value).monospacedDigit().foregroundStyle(.secondary)
                    }
                }
                .frame(minHeight: 44, alignment: .leading)
                .contentShape(Rectangle())
            }
        }
        .buttonStyle(.plain)
        .accessibilityLabel("listeningGain.title")
        .accessibilityValue(Text(verbatim: value))
        .accessibilityIdentifier("listeningGain.open")
        .sheet(isPresented: $showing) {
            ListeningGainSheet().environmentObject(playback)
        }
    }
}

@MainActor
private struct ListeningGainSheet: View {
    @EnvironmentObject private var playback: Playback
    @Environment(\.dismiss) private var dismiss
    @Environment(\.locale) private var locale
    @Environment(\.scenePhase) private var scenePhase
    @State private var owner = UUID()

    private var gain: ListeningGain { playback.listeningGain }
    private var value: Int { gain.previewPercent(for: owner) ?? gain.savedPercent }

    private var fineAdjustment: some View {
        ViewThatFits(in: .horizontal) {
            HStack(spacing: 12) {
                stepButton(-1)
                readout
                stepButton(1)
            }
            VStack(spacing: 8) {
                readout
                HStack(spacing: 12) {
                    stepButton(-1)
                    stepButton(1)
                }
            }
        }
        .frame(maxWidth: .infinity)
    }

    private var readout: some View {
        Text(verbatim: listeningGainValue(value, locale: locale))
            .font(.title.monospacedDigit())
            .fixedSize(horizontal: true, vertical: false)
            .accessibilityHidden(true)
    }

    private func stepButton(_ delta: Int) -> some View {
        let decreasing = delta < 0
        return Button {
            // Read the live draft so rapid taps still move exactly one point each.
            guard let current = playback.listeningGain.previewPercent(for: owner) else { return }
            playback.previewListeningGain(Double(current + delta), owner: owner)
        } label: {
            HStack(spacing: 4) {
                Image(systemName: decreasing ? "minus" : "plus")
                Text(verbatim: listeningGainValue(1, locale: locale)).monospacedDigit()
            }
            .font(.subheadline.weight(.semibold))
            .fixedSize(horizontal: true, vertical: false)
            .frame(minWidth: 44, minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.bordered)
        .disabled(!gain.isEditing(owner) || !(0...100).contains(value + delta))
        .accessibilityLabel(Text(decreasing
            ? LocalizedStringKey("listeningGain.decreaseOne")
            : LocalizedStringKey("listeningGain.increaseOne")))
        .accessibilityValue(Text(verbatim: listeningGainValue(value, locale: locale)))
        .accessibilityIdentifier(decreasing ? "listeningGain.decreaseOne" : "listeningGain.increaseOne")
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    Text("listeningGain.help")
                        .foregroundStyle(.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                    fineAdjustment
                    Slider(value: Binding(
                        get: { Double(value) },
                        set: { playback.previewListeningGain($0, owner: owner) }
                    ), in: 0...100, step: 1)
                    .frame(minHeight: 44)
                    .disabled(!gain.isEditing(owner))
                    .accessibilityLabel("listeningGain.title")
                    .accessibilityValue(Text(verbatim: listeningGainValue(value, locale: locale)))
                    .accessibilityIdentifier("listeningGain.slider")
                    Button {
                        if playback.applyListeningGain(owner) { dismiss() }
                    } label: {
                        Text("listeningGain.apply")
                            .frame(maxWidth: .infinity, minHeight: 44)
                    }
                    .buttonStyle(.borderedProminent)
                    .disabled(!gain.isEditing(owner))
                    .accessibilityIdentifier("listeningGain.apply")
                }
                .padding()
                .frame(maxWidth: 520, alignment: .leading)
                .frame(maxWidth: .infinity, alignment: .center)
            }
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .principal) {
                    Text("listeningGain.title").font(.headline).accessibilityAddTraits(.isHeader)
                }
                ToolbarItem(placement: .cancellationAction) {
                    Button("action.cancel") {
                        playback.cancelListeningGain(owner)
                        dismiss()
                    }
                    .accessibilityIdentifier("listeningGain.cancel")
                }
            }
        }
        .onAppear { playback.beginListeningGain(owner) }
        .onChange(of: scenePhase) { phase in
            if phase == .active { playback.beginListeningGain(owner) }
            else { playback.cancelListeningGain(owner) }
        }
        .onDisappear { playback.cancelListeningGain(owner) }
    }
}
