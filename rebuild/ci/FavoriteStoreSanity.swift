import Foundation

@main
struct FavoriteStoreSanity {
    @MainActor static func main() {
        let suite = "com.earhaven.rebuild.qa." + UUID().uuidString
        let defaults = UserDefaults(suiteName: suite)!
        defer { defaults.removePersistentDomain(forName: suite) }
        let key = "library.favoriteFileNames.v1"
        let track = URL(fileURLWithPath: "/original/Audio/雨 #1.m4a", isDirectory: false)
        let copy = URL(fileURLWithPath: "/other/Audio/雨 #1.m4a", isDirectory: false)
        let other = URL(fileURLWithPath: "/other/Audio/雨 #1.wav", isDirectory: false)
        let store = FavoriteStore(defaults: defaults)
        precondition(store.ids.isEmpty)
        store.toggle(track)
        precondition(store.contains(copy))
        precondition(!store.contains(other))
        precondition(defaults.stringArray(forKey: key) == ["雨 #1.m4a"])
        let second = FavoriteStore(defaults: defaults)
        precondition(second.contains(track))
        second.toggle(other)
        store.remove(copy)
        precondition(store.ids == ["雨 #1.wav"])
        store.remove(copy)
        store.toggle(URL(string: "https://example.invalid/audio.mp3")!)
        precondition(store.ids == ["雨 #1.wav"])
        store.toggle(other)
        precondition(FavoriteStore(defaults: defaults).ids.isEmpty)
        defaults.set(["..", ".", "/tmp/file.mp3", "", "a.mp3", "a.mp3", 42] as [Any], forKey: key)
        precondition(FavoriteStore(defaults: defaults).ids == ["a.mp3"])
        defaults.set(9, forKey: key)
        precondition(FavoriteStore(defaults: defaults).ids.isEmpty)
        print("iOS FavoriteStore checks passed.")
    }
}
