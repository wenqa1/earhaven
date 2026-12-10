import EarHavenDomain
import Foundation
import PhotosUI
import SwiftUI
import UIKit

extension ImportReview: Identifiable {
    var id: String { job.id }
}

private enum ImportLayout {
    static let coverSize: CGFloat = 144
    static let rowCoverSize: CGFloat = 44
    static let frameWidth: CGFloat = 112
    static let contentInset: CGFloat = 20
    static let groupSpacing: CGFloat = 16
    static let itemSpacing: CGFloat = 12
    static let contentRadius: CGFloat = 18
    static let target: CGFloat = 44
}

struct SavedArtwork: View {
    let path: String?
    var compact = false
    @State private var image: UIImage?

    var body: some View {
        if let path {
            Group {
                if let image { Image(uiImage: image).resizable().scaledToFill() }
                else { Image(systemName: "music.note").frame(maxWidth: .infinity, maxHeight: .infinity) }
            }
            .frame(width: compact ? ImportLayout.rowCoverSize : ImportLayout.coverSize,
                   height: compact ? ImportLayout.rowCoverSize : ImportLayout.coverSize)
            .clipShape(RoundedRectangle(cornerRadius: ImportLayout.contentRadius))
            .accessibilityHidden(true)
            .task(id: path) {
                let data = await Task.detached(priority: .utility) {
                    guard let url = try? LocalPlaybackLibrary.fileURL(for: path) else { return nil as Data? }
                    return try? Data(contentsOf: url)
                }.value
                if !Task.isCancelled { image = data.flatMap { UIImage(data: $0) } }
            }
        }
    }
}

struct ImportJobsView: View {
    @ObservedObject var model: PlaybackHomeModel

    var body: some View {
        if !model.importJobs.isEmpty {
            VStack(alignment: .leading, spacing: ImportLayout.groupSpacing) {
                Text("导入任务").font(.headline).accessibilityAddTraits(.isHeader)
                ForEach(model.importJobs) { job in
                    VStack(alignment: .leading, spacing: ImportLayout.itemSpacing) {
                        Text(job.displayName)
                            .font(.subheadline.weight(.medium))
                            .accessibilityIdentifier("import.job.\(job.displayName)")
                        if job.stage != .failed, job.stage != .confirming {
                            ProgressView(stageLabel(job.stage), value: job.progress)
                                .accessibilityIdentifier("import.stage.\(job.displayName).\(job.stage.rawValue)")
                        } else if let message = model.failureMessages[job.id] {
                            Text(message).font(.footnote).foregroundStyle(.secondary)
                                .accessibilityIdentifier("import.failure.\(job.displayName)")
                        }
                        ViewThatFits {
                            HStack { actions(job) }
                            VStack(alignment: .leading, spacing: 0) { actions(job) }
                        }
                    }
                    Divider()
                }
            }
        } else if model.isImporting {
            ProgressView("正在导入")
        }
    }

    @ViewBuilder
    private func actions(_ job: ImportJob) -> some View {
        if job.stage == .confirming {
            Button("选择封面") { Task { await model.review(job) } }
                .frame(minHeight: ImportLayout.target)
                .accessibilityIdentifier("import.review.\(job.displayName)")
        } else if job.stage == .failed {
            Button("重试") { model.retry(job) }
                .disabled(model.isImporting)
                .frame(minHeight: ImportLayout.target)
        }
        Button("取消导入", role: .destructive) { Task { await model.cancel(job) } }
            .frame(minHeight: ImportLayout.target)
            .accessibilityIdentifier("import.cancel.\(job.displayName)")
    }

    private func stageLabel(_ stage: ImportStage) -> String {
        switch stage {
        case .queued: return "等待处理"
        case .probing: return "正在检查文件"
        case .extracting: return "正在提取音频"
        case .covering: return "正在生成封面"
        default: return "正在处理"
        }
    }
}

struct ImportReviewSheet: View {
    let review: ImportReview
    @ObservedObject var model: PlaybackHomeModel
    @State private var selected: ImportFrameCandidate?
    @State private var photo: PhotosPickerItem?
    @State private var custom: Data?
    @State private var photoLoading = false
    @State private var photoFailed = false
    @State private var trash = false

    init(review: ImportReview, model: PlaybackHomeModel) {
        self.review = review
        self.model = model
        let suggested = review.job.candidateFrames.first { $0.isSuggested == true }
        _selected = State(initialValue: review.savedChoice == nil ? suggested : review.savedChoice?.frame)
        _custom = State(initialValue: review.savedChoice?.photo)
        _trash = State(initialValue: review.canTrashSource && review.savedChoice?.trashSource == true)
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: ImportLayout.groupSpacing) {
                HStack(alignment: .firstTextBaseline) {
                    Text("选择封面").font(.title2.weight(.semibold)).accessibilityAddTraits(.isHeader)
                    Spacer()
                    Button("稍后处理") { model.closeReview() }
                        .frame(minHeight: ImportLayout.target)
                        .disabled(model.isConfirming)
                        .accessibilityIdentifier("import.review.later")
                }
                Text(review.job.displayName).font(.subheadline).foregroundStyle(.secondary)
                    .accessibilityIdentifier("import.review.title")
                if let preview = custom ?? selected?.imagePath.flatMap({ review.artwork[$0] }), let image = UIImage(data: preview) {
                    Image(uiImage: image).resizable().scaledToFit()
                        .frame(maxHeight: ImportLayout.coverSize)
                        .clipShape(RoundedRectangle(cornerRadius: ImportLayout.contentRadius))
                        .accessibilityLabel("选中的封面")
                }
                if !review.job.candidateFrames.isEmpty {
                    ScrollView(.horizontal) {
                        HStack(alignment: .top, spacing: ImportLayout.itemSpacing) {
                            ForEach(Array(review.job.candidateFrames.enumerated()), id: \.offset) { item in
                                let frame = item.element
                                if let path = frame.imagePath, let data = review.artwork[path], let image = UIImage(data: data) {
                                    frameButton(frame, image: image, index: item.offset)
                                }
                            }
                        }
                    }
                }
                PhotosPicker(selection: $photo, matching: .images) {
                    Label("从相册选图", systemImage: "photo")
                        .frame(minHeight: ImportLayout.target)
                }
                .disabled(model.isConfirming)
                .accessibilityIdentifier("import.review.photos")
                if photoLoading { ProgressView("正在读取图片") }
                if photoFailed { Text("无法读取图片，请重新选择。").font(.footnote).foregroundStyle(.secondary) }
                if selected != nil || custom != nil {
                    Button("不使用封面") { selected = nil; custom = nil; photo = nil }
                        .frame(minHeight: ImportLayout.target)
                }
                if review.canTrashSource {
                    Toggle("导入后将源视频移到最近删除", isOn: $trash)
                        .frame(minHeight: ImportLayout.target)
                }
                if model.isConfirming {
                    ProgressView(model.isCommittingImport ? "正在写入资料库" : "正在保存")
                        .accessibilityIdentifier(model.isCommittingImport ? "import.review.committing" : "import.review.saving")
                }
                Button {
                    Task { await model.confirm(review, selection: selected, photo: custom, trash: trash) }
                } label: {
                    Text("保存音频").frame(maxWidth: .infinity, minHeight: ImportLayout.target)
                }
                .buttonStyle(.borderedProminent)
                .disabled(model.isConfirming || photoLoading)
                .accessibilityIdentifier("import.review.save")
                Button("取消导入", role: .destructive) { Task { await model.cancel(review.job) } }
                    .frame(minHeight: ImportLayout.target)
                    .disabled(model.isConfirming)
                    .accessibilityIdentifier("import.review.cancel")
            }
            .padding(ImportLayout.contentInset)
            .frame(maxWidth: 560)
            .frame(maxWidth: .infinity)
        }
        .interactiveDismissDisabled(model.isConfirming)
        .task(id: photo) {
            guard let photo else { photoLoading = false; return }
            photoLoading = true
            let data = try? await photo.loadTransferable(type: Data.self)
            if !Task.isCancelled, self.photo == photo {
                photoLoading = false
                photoFailed = data == nil || data.flatMap { UIImage(data: $0) } == nil
                if !photoFailed { custom = data; selected = nil }
            }
        }
    }

    private func frameButton(_ frame: ImportFrameCandidate, image: UIImage, index: Int) -> some View {
        Button {
            selected = frame
            custom = nil
            photo = nil
        } label: {
            VStack(alignment: .leading) {
                Image(uiImage: image).resizable().scaledToFill()
                    .frame(width: ImportLayout.frameWidth, height: ImportLayout.frameWidth * 0.68)
                    .clipped()
                    .clipShape(RoundedRectangle(cornerRadius: ImportLayout.contentRadius))
                    .accessibilityHidden(true)
                Label(frame.isSuggested == true ? "推荐帧" : String(format: "%.1f 秒", Double(frame.positionMs) / 1_000),
                      systemImage: selected == frame ? "checkmark.circle.fill" : "circle")
                    .font(.caption)
            }
        }
        .buttonStyle(.plain)
        .disabled(model.isConfirming)
        .accessibilityAddTraits(selected == frame ? .isSelected : [])
        .accessibilityIdentifier("import.review.frame.\(index)")
    }
}
