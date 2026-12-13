import Combine
import Foundation

/// AudioLibrary owns a flat directory and never overwrites a same-named copy.
/// Keep just the filename: the sandbox's absolute path can change between launches.
@MainActor
final class FavoriteStore: ObservableObject {
    @Published private(set) var ids: Set<String>

    private static let key = "library.favoriteFileNames.v1"
    private let defaults: UserDefaults
    private var changes: AnyCancellable?

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        ids = Self.read(defaults)
        // Each iPad window can own a ListeningRoom. Keep their selections in sync.
        changes = NotificationCenter.default.publisher(for: UserDefaults.didChangeNotification, object: defaults)
            .receive(on: DispatchQueue.main)
            .sink { [weak self] _ in
                guard let self else { return }
                let current = Self.read(self.defaults)
                if current != self.ids { self.ids = current }
            }
    }

    func contains(_ url: URL) -> Bool {
        guard let name = Self.identifier(url) else { return false }
        return ids.contains(name)
    }

    func toggle(_ url: URL) {
        guard let name = Self.identifier(url) else { return }
        var next = Self.read(defaults)
        if !next.insert(name).inserted { next.remove(name) }
        save(next)
    }

    func remove(_ url: URL) {
        guard let name = Self.identifier(url) else { return }
        var next = Self.read(defaults)
        if next.remove(name) != nil {
            save(next)
        } else if ids != next {
            ids = next
        }
    }

    private func save(_ names: Set<String>) {
        defaults.set(names.sorted(), forKey: Self.key)
        ids = names
    }

    private static func read(_ defaults: UserDefaults) -> Set<String> {
        let values = defaults.array(forKey: key) ?? []
        return Set(values.compactMap { value -> String? in
            guard let name = value as? String, valid(name) else { return nil }
            return name
        })
    }

    private static func identifier(_ url: URL) -> String? {
        guard url.isFileURL, !url.hasDirectoryPath else { return nil }
        let name = url.lastPathComponent
        return valid(name) ? name : nil
    }

    private static func valid(_ name: String) -> Bool {
        !name.isEmpty && name != "." && name != ".." &&
            name.utf8.count <= 1024 && !name.contains("/") && !name.contains("\0")
    }
}
