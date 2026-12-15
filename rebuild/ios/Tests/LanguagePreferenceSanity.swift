import Foundation

@main
struct LanguagePreferenceSanity {
    static func main() {
        let saved = InterfaceLanguage(rawValue: "english")
        precondition(saved == .english)
        precondition(InterfaceLanguage(rawValue: "future-option") == nil)
        precondition(InterfaceLanguage.system.autonym == nil)
        let cases: [(InterfaceLanguage, String, String)] = [
            (.simplifiedChinese, "简体中文", "zh-Hans"),
            (.britishEnglish, "English (UK)", "en-GB"),
            (.english, "English (US)", "en-US"),
            (.japanese, "日本語", "ja"),
            (.korean, "한국어", "ko")
        ]
        precondition(InterfaceLanguage.allCases.count == cases.count + 1)
        for identifier in ["fr-FR", "en-AU", "zh-Hans-SG", "ja-JP", "ko-KR", "en-GB", "en-US"] {
            let device = Locale(identifier: identifier)
            precondition(InterfaceLanguage.system.resolved(fallback: device) == device)
            for (language, label, localeID) in cases {
                precondition(InterfaceLanguage(rawValue: language.rawValue) == language)
                precondition(language.autonym == label)
                precondition(language.resolved(fallback: device) == Locale(identifier: localeID))
            }
        }
        print("Language preference round-trip, regional overrides and system fallback passed.")
    }
}
