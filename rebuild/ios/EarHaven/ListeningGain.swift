import CoreFoundation
import Foundation

/// App-only gain. A draft belongs to its visible editor and never writes preferences by itself.
struct ListeningGain: Equatable {
    static let preferenceKey = "playback.listeningGainPercent"
    static let defaultPercent = 100

    private struct Draft: Equatable {
        let owner: UUID
        var percent: Int
    }

    private(set) var savedPercent: Int
    private var draft: Draft?

    init(stored: Any? = nil) {
        guard let stored else {
            savedPercent = Self.defaultPercent
            return
        }
        // Stored values are integral percentages. A bad value fails closed, not at full volume.
        guard let number = stored as? NSNumber, CFGetTypeID(number) != CFBooleanGetTypeID() else {
            savedPercent = 0
            return
        }
        let value = number.doubleValue
        savedPercent = value.isFinite && (0...100).contains(value) && value.rounded(.towardZero) == value
            ? Int(value) : 0
    }

    var percent: Int { draft?.percent ?? savedPercent }
    var fraction: Float { Float(percent) / 100 }

    func isEditing(_ owner: UUID) -> Bool { draft?.owner == owner }
    func previewPercent(for owner: UUID) -> Int? { isEditing(owner) ? draft?.percent : nil }

    @discardableResult
    mutating func begin(_ owner: UUID) -> Bool {
        guard !isEditing(owner) else { return false }
        draft = Draft(owner: owner, percent: savedPercent)
        return true
    }

    @discardableResult
    mutating func preview(_ value: Double, owner: UUID) -> Bool {
        guard isEditing(owner), value.isFinite, (0...100).contains(value) else { return false }
        let rounded = Int(value.rounded())
        guard rounded != draft?.percent else { return false }
        draft?.percent = rounded
        return true
    }

    @discardableResult
    mutating func apply(_ owner: UUID) -> Int? {
        guard let draft, draft.owner == owner else { return nil }
        savedPercent = draft.percent
        self.draft = nil
        return savedPercent
    }

    @discardableResult
    mutating func discard(_ owner: UUID? = nil) -> Bool {
        guard let draft, owner == nil || owner == draft.owner else { return false }
        self.draft = nil
        return true
    }
}
