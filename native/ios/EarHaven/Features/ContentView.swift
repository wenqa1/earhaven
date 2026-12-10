import EarHavenDomain
import Foundation
import SwiftUI
import UniformTypeIdentifiers

struct ContentView: View {
    let model: PlaybackHomeModel?
    let playbackSetupMessage: String?
    let storageSetupMessage: String?

    var body: some View {
        if let model {
            PlaybackHome(model: model)
        } else {
            VStack(spacing: 12) {
                Text("静听")
                    .font(.title2.weight(.semibold))
                    .accessibilityIdentifier("home.brand")
                if let storageSetupMessage {
                    Text(storageSetupMessage)
                        .accessibilityIdentifier("home.storage-setup-error")
                }
                if let playbackSetupMessage {
                    Text(playbackSetupMessage)
                        .accessibilityIdentifier("home.playback-setup-error")
                }
            }
            .padding()
            .multilineTextAlignment(.center)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
    }
}

private struct PlaybackHome: View {
    @ObservedObject var model: PlaybackHomeModel
    @Environment(\.scenePhase) private var scenePhase
    @State private var showingFileImporter = false
    @State private var showingSleepTimer = false
    @State private var scrubbing = false
    @State private var scrubPosition = 0.0

    private var state: PlaybackState { model.state }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 24) {
                ViewThatFits(in: .horizontal) {
                    HStack { brand; Spacer(); importButton }
                    VStack(alignment: .leading, spacing: 12) { brand; importButton }
                }
                if let track = state.current {
                    player(track)
                } else if state.sleepTimer != .off {
                    sleepTimerButton
                }
                if let message = model.libraryMessage {
                    Text(message).font(.footnote).foregroundStyle(.secondary)
                }
                ImportJobsView(model: model)
                if model.tracks.isEmpty {
                    Text("资料库暂无音频").foregroundStyle(.secondary)
                } else {
                    VStack(alignment: .leading, spacing: 0) {
                        ForEach(model.tracks, id: \.location.id) { track in
                            Button {
                                Task { await model.play(track) }
                            } label: {
                                HStack(spacing: 12) {
                                    if let path = track.artworkPath { SavedArtwork(path: path, compact: true) }
                                    else {
                                        Image(systemName: track.location.id == state.locationID ? "waveform" : "music.note")
                                            .accessibilityHidden(true)
                                    }
                                    Text(track.audio.title).frame(maxWidth: .infinity, alignment: .leading)
                                }
                                .padding(.vertical, 12)
                                .contentShape(Rectangle())
                            }
                            .buttonStyle(.plain)
                            .accessibilityLabel(track.audio.title)
                            Divider()
                        }
                    }
                }
            }
            .frame(maxWidth: 640)
            .padding(20)
            .frame(maxWidth: .infinity)
        }
        .fileImporter(isPresented: $showingFileImporter, allowedContentTypes: [.audio, .movie, .video], allowsMultipleSelection: true) { result in
            Task { await model.importFiles(result) }
        }
        .sheet(isPresented: $showingSleepTimer) {
            SleepTimerSheet(model: model)
                .presentationDragIndicator(.visible)
        }
        .sheet(item: Binding(get: { model.importReview }, set: { if $0 == nil { model.closeReview() } })) { review in
            ImportReviewSheet(review: review, model: model)
                .presentationDragIndicator(.visible)
        }
        .task { await model.observe() }
        .task { await model.start() }
        .onChange(of: scenePhase) { phase in
            if phase != .active { send(.checkpoint) }
            Task { await model.sceneDidChange(isActive: phase == .active, isBackground: phase == .background) }
        }
        .onChange(of: state.sessionID) { _ in scrubbing = false }
    }

    private var brand: some View {
        Text("静听").font(.largeTitle.weight(.semibold)).accessibilityIdentifier("home.brand")
    }

    private var importButton: some View {
        Button {
            showingFileImporter = true
        } label: {
            Label("导入音视频", systemImage: "plus")
        }
        .buttonStyle(.borderedProminent)
        .disabled(model.isImporting || model.isConfirming)
        .accessibilityIdentifier("library.import")
    }

    private func player(_ track: AudioItem) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            if let path = model.tracks.first(where: { $0.location.id == state.locationID })?.artworkPath {
                SavedArtwork(path: path)
            }
            Text(track.title).font(.title2.weight(.semibold)).accessibilityIdentifier("player.title")
            Text(statusLabel).font(.subheadline).foregroundStyle(.secondary).accessibilityIdentifier("player.status")
            if let duration = state.durationMs, duration > 0 {
                Slider(value: scrubber, in: 0...Double(duration)) { editing in
                    if editing {
                        scrubPosition = Double(state.positionMs)
                        scrubbing = true
                    } else if scrubbing {
                        send(.seek(positionMs: Int64(scrubPosition)))
                        scrubbing = false
                    }
                }
                .disabled(!state.canSeek)
                .accessibilityLabel("播放进度")
                .accessibilityIdentifier("player.seek")
                HStack {
                    Text(timeLabel(state.positionMs)).accessibilityIdentifier("player.position")
                    Spacer()
                    Text(timeLabel(duration))
                }
                .font(.caption.monospacedDigit())
                .foregroundStyle(.secondary)
                #if DEBUG && targetEnvironment(simulator)
                if ProcessInfo.processInfo.environment["EARHAVEN_UI_TEST_OBSERVE_CHECKPOINT"] == "1",
                   let persistedPosition = state.persistedPositionMs {
                    Text(timeLabel(persistedPosition)).accessibilityIdentifier("test.persisted-position")
                }
                #endif
            }
            ViewThatFits(in: .horizontal) {
                HStack { transport; Spacer(); modePicker; sleepTimerButton }
                VStack(alignment: .leading) {
                    transport
                    ViewThatFits(in: .horizontal) {
                        HStack { modePicker; Spacer(minLength: 0); sleepTimerButton }
                        VStack(alignment: .leading) { modePicker; sleepTimerButton }
                    }
                }
            }
        }
        .padding(16)
        .background(.thinMaterial, in: RoundedRectangle(cornerRadius: 18))
    }

    private var scrubber: Binding<Double> {
        Binding {
            scrubbing ? scrubPosition : Double(state.positionMs)
        } set: { position in
            if scrubbing { scrubPosition = position }
            else { send(.seek(positionMs: Int64(position))) }
        }
    }

    private var transport: some View {
        HStack(spacing: 12) {
            Button { send(.previous) } label: { Image(systemName: "backward.end.fill") }
                .accessibilityLabel("上一条")
                .accessibilityIdentifier("player.previous")
                .disabled((state.currentIndex ?? 0) == 0)
            Button { send(state.isPlayRequested ? .pause : .play) } label: {
                Image(systemName: state.isPlayRequested ? "pause.fill" : "play.fill")
            }
            .accessibilityLabel(state.isPlayRequested ? "暂停" : "播放")
            .accessibilityIdentifier("player.toggle")
            Button { send(.next) } label: { Image(systemName: "forward.end.fill") }
                .accessibilityLabel("下一条")
                .accessibilityIdentifier("player.next")
                .disabled(state.currentIndex.map { $0 + 1 >= state.queue.count } ?? true)
        }
        .buttonStyle(.bordered)
        .controlSize(.large)
    }

    private var modePicker: some View {
        Menu {
            Picker("播放模式", selection: Binding {
                state.completionMode
            } set: { mode in
                send(.setCompletionMode(mode))
            }) {
                Text("单条播放").tag(PlaybackCompletionMode.single)
                Text("连续播放").tag(PlaybackCompletionMode.continuous)
                Text("单曲循环").tag(PlaybackCompletionMode.repeatOne)
            }
        } label: {
            Label(modeLabel, systemImage: "repeat")
        }
        .accessibilityIdentifier("player.mode")
    }

    private var sleepTimerButton: some View {
        let active = state.sleepTimer != .off
        return Button {
            showingSleepTimer = true
        } label: {
            Label(active ? state.sleepTimer.summary : "定时", systemImage: active ? "moon.fill" : "moon")
                .monospacedDigit()
                .frame(minHeight: 44)
        }
        .accessibilityLabel("定时关闭")
        .accessibilityValue(state.sleepTimer.summary)
        .accessibilityIdentifier("player.sleep-timer")
    }

    private var modeLabel: String {
        switch state.completionMode {
        case .single: "单条播放"
        case .continuous: "连续播放"
        case .repeatOne: "单曲循环"
        }
    }

    private var statusLabel: String {
        switch state.status {
        case .idle: "等待播放"
        case .buffering: "正在载入"
        case .playing: "正在播放"
        case .paused: "已暂停"
        case .ended: "播放结束"
        case .failed:
            switch state.failure {
            case .unavailableLocation: "音频文件不可用"
            case .unreadableCheckpoint: "无法读取续播位置"
            case .unreadableAudio: "音频无法播放"
            case .unavailableAudioSession: "无法启动音频输出"
            case nil: "播放失败"
            }
        }
    }

    private func timeLabel(_ positionMs: Int64) -> String {
        let seconds = positionMs / 1_000
        let remainder = seconds % 60
        return "\(seconds / 60):\(remainder < 10 ? "0" : "")\(remainder)"
    }

    private func send(_ command: PlaybackCommand) {
        Task { await model.send(command) }
    }
}


private struct SleepTimerSheet: View {
    @ObservedObject var model: PlaybackHomeModel
    @Environment(\.dismiss) private var dismiss
    @State private var customMinutes = 25
    @State private var choosingCustom = false

    private var timer: SleepTimerState { model.state.sleepTimer }

    var body: some View {
        VStack {
            HStack {
                Text("定时关闭").font(.headline).accessibilityAddTraits(.isHeader)
                Spacer()
                Button("完成") { dismiss() }
                    .frame(minHeight: 44)
                    .accessibilityIdentifier("sleep-timer.done")
            }
            .padding(.horizontal)
            List {
                if model.state.sleepTimerSaveFailed {
                    Text("无法保存定时变更，请重试。")
                        .font(.footnote)
                        .foregroundStyle(.secondary)
                }
                if timer != .off {
                    Section {
                        Text(timer.summary)
                            .monospacedDigit()
                            .accessibilityIdentifier("sleep-timer.active")
                        Button("取消定时", role: .destructive) { send(.cancelSleepTimer) }
                            .accessibilityIdentifier("sleep-timer.cancel")
                    }
                }
                Section("播完关闭") {
                    completionOption("播完当前", mode: .endOfCurrent, state: .endOfCurrent)
                        .accessibilityIdentifier("sleep-timer.current")
                    completionOption("播完列表", mode: .endOfQueue, state: .endOfQueue)
                        .accessibilityIdentifier("sleep-timer.queue")
                }
                Section("倒计时") {
                    ForEach(SleepTimer.presetMinutes, id: \.self) { minutes in
                        Button("\(minutes) 分钟") { startCountdown(minutes) }
                            .accessibilityIdentifier("sleep-timer.preset.\(minutes)")
                    }
                    DisclosureGroup("自定义时长", isExpanded: $choosingCustom) {
                        Picker("分钟", selection: $customMinutes) {
                            ForEach(SleepTimer.minuteRange, id: \.self) { minutes in
                                Text("\(minutes) 分钟").tag(minutes)
                            }
                        }
                        .pickerStyle(.wheel)
                        .accessibilityIdentifier("sleep-timer.custom-minutes")
                        Button("启动倒计时") {
                            startCountdown(customMinutes)
                            choosingCustom = false
                        }
                        .accessibilityIdentifier("sleep-timer.start-custom")
                    }
                }
            }
            .listStyle(.insetGrouped)
        }
    }

    private func completionOption(_ title: String, mode: SleepTimerMode, state: SleepTimerState) -> some View {
        Button { send(.setSleepTimer(mode)) } label: {
            Label(title, systemImage: timer == state ? "checkmark.circle.fill" : "circle")
        }
        .disabled(model.state.current == nil)
        .accessibilityAddTraits(timer == state ? .isSelected : [])
    }

    private func startCountdown(_ minutes: Int) {
        send(.setSleepTimer(.countdown(minutes: minutes)))
    }

    private func send(_ command: PlaybackCommand) {
        Task { await model.send(command) }
    }
}

private extension SleepTimerState {
    var summary: String {
        switch self {
        case .off:
            return "未开启"
        case .countdown(let remainingMs):
            let seconds = remainingMs / 1_000 + (remainingMs % 1_000 == 0 ? 0 : 1)
            return "剩余 \(seconds / 60):\(String(format: "%02lld", seconds % 60))"
        case .endOfCurrent:
            return "播完当前"
        case .endOfQueue:
            return "播完列表"
        }
    }
}
