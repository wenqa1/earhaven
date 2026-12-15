import Foundation

enum InterfaceLanguage: String, CaseIterable {
    case system, simplifiedChinese, traditionalChinese, britishEnglish, english, japanese, korean

    // Preserve "english", the raw value already saved in appearance.language.
    // Only the system option needs localisation; all other labels are endonyms.
    var autonym: String? {
        switch self {
        case .system: return nil
        case .simplifiedChinese: return "简体中文"
        case .traditionalChinese: return "繁體中文"
        case .britishEnglish: return "English (UK)"
        case .english: return "English (US)"
        case .japanese: return "日本語"
        case .korean: return "한국어"
        }
    }

    func resolved(fallback: Locale) -> Locale {
        switch self {
        case .system: return fallback
        case .simplifiedChinese: return Locale(identifier: "zh-Hans")
        case .traditionalChinese: return Locale(identifier: "zh-Hant")
        case .britishEnglish: return Locale(identifier: "en-GB")
        case .english: return Locale(identifier: "en-US")
        case .japanese: return Locale(identifier: "ja")
        case .korean: return Locale(identifier: "ko")
        }
    }
}
