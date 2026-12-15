import Foundation

@main
struct ListeningGainSanity {
    static func main() {
        precondition(ListeningGain().savedPercent == 100)
        for percent in 0...100 {
            let gain = ListeningGain(stored: NSNumber(value: percent))
            precondition(gain.percent == percent && gain.savedPercent == percent)
            precondition(gain.fraction.isFinite && (0...1).contains(gain.fraction))
        }
        for corrupt in [true, "-12", "65", NSNumber(value: -1), NSNumber(value: 101),
                        NSNumber(value: 9.5), NSNumber(value: Double.nan),
                        NSNumber(value: Double.infinity), ["volume": 90]] as [Any] {
            precondition(ListeningGain(stored: corrupt).fraction == 0)
        }

        let editor = UUID()
        let later = UUID()
        var gain = ListeningGain(stored: 70)
        precondition(!gain.preview(100, owner: editor))
        precondition(gain.begin(editor))
        precondition(gain.preview(19.8, owner: editor))
        precondition(gain.percent == 20 && gain.savedPercent == 70)
        precondition(!gain.begin(editor) && gain.previewPercent(for: editor) == 20)
        for invalid in [-0.001, 100.001, Double.nan, Double.infinity, -Double.infinity] {
            precondition(!gain.preview(invalid, owner: editor))
            precondition(gain.percent == 20)
        }
        precondition(gain.begin(later) && gain.percent == 70)
        precondition(!gain.discard(editor) && gain.apply(editor) == nil)
        precondition(gain.preview(37, owner: later))
        precondition(gain.discard(later) && gain.percent == 70)
        precondition(gain.begin(later) && gain.preview(40, owner: later))
        precondition(gain.apply(later) == 40 && gain.percent == 40)
        precondition(!gain.discard(later))
        precondition(ListeningGain(stored: NSNumber(value: gain.savedPercent)).percent == 40)

        let now = ContinuousClock().now
        var timer = SleepTimer()
        precondition(timer.arm(minutes: 1, now: now))
        var fade = SleepTimer.Fade()
        _ = fade.step(plan: timer.plan, now: now.advanced(by: .seconds(55)), playing: true)
        close(fade.volume(baseGain: gain.fraction), 0.20)
        precondition(gain.begin(editor) && gain.preview(0, owner: editor))
        close(fade.volume(baseGain: gain.fraction), 0)
        precondition(gain.discard(editor))
        close(fade.volume(baseGain: gain.fraction), 0.20)
        precondition(gain.begin(editor) && gain.preview(25, owner: editor))
        precondition(gain.apply(editor) == 25)
        close(fade.volume(baseGain: gain.fraction), 0.125)

        // Timer cancellation restores the user's level, not 100%.
        timer.cancel()
        _ = fade.step(plan: timer.plan, now: now.advanced(by: .seconds(55)), playing: true)
        close(fade.volume(baseGain: gain.fraction), 0.125)
        _ = fade.step(plan: timer.plan, now: now.advanced(by: .milliseconds(55_500)), playing: true)
        close(fade.volume(baseGain: gain.fraction), 0.25)

        // Replacements, background/owner cancellation and a fully recovered fade cannot unmute saved zero.
        precondition(gain.begin(editor) && gain.preview(0, owner: editor) && gain.apply(editor) == 0)
        precondition(timer.arm(minutes: 1, now: now))
        _ = fade.step(plan: timer.plan, now: now.advanced(by: .seconds(58)), playing: true)
        close(fade.volume(baseGain: gain.fraction), 0)
        precondition(gain.begin(later) && gain.preview(6, owner: later))
        precondition(gain.discard() && gain.savedPercent == 0 && !gain.isEditing(later))
        timer.cancel()
        _ = fade.step(plan: timer.plan, now: now.advanced(by: .seconds(58)), playing: true)
        _ = fade.step(plan: timer.plan, now: now.advanced(by: .milliseconds(58_500)), playing: true)
        close(fade.volume(baseGain: gain.fraction), 0)
        print("Listening gain persistence bounds, rollback ownership, sleep fade and mute invariants passed.")
    }

    private static func close(_ a: Float, _ b: Float) {
        precondition(abs(a - b) <= 0.0001, "\(a) != \(b)")
    }
}
