import re
from pathlib import Path


IMPORT = re.compile(
    r"(?:^|;)\s*"
    r"(?:(?:@\w+(?:\([^\n)]*\))?|public|package|internal|fileprivate|private)\s+)*"
    r"import\s+(?:(?:typealias|struct|class|enum|protocol|let|var|func)\s+)?"
    r"`?([A-Za-z_]\w*)`?",
    re.MULTILINE,
)


def main() -> int:
    ios = Path(__file__).resolve().parents[1]
    sources = ios / "EarHavenCore" / "Sources"
    app = ios / "EarHaven"
    composition_root = app / "EarHavenApp.swift"
    playback = app / "Playback"
    layers = {
        sources / "EarHavenDomain": set(),
        sources / "EarHavenData": {"CoreData", "EarHavenDomain", "Foundation"},
        app: {"Combine", "EarHavenDomain", "Foundation", "SwiftUI", "UniformTypeIdentifiers"},
    }
    violations = []

    for directory, allowed in layers.items():
        for file in sorted(directory.rglob("*.swift")):
            allowed_in_file = allowed
            if file == composition_root:
                allowed_in_file = allowed | {"EarHavenData"}
            elif playback in file.parents:
                allowed_in_file = allowed | {"AVFAudio", "AVFoundation", "CryptoKit", "ImageIO", "MediaPlayer", "UIKit"}
            elif file == app / "Features" / "ImportReviewSheet.swift":
                allowed_in_file = allowed | {"PhotosUI", "UIKit"}
            text = file.read_text(encoding="utf-8")
            for match in IMPORT.finditer(text):
                module = match.group(1)
                if module not in allowed_in_file:
                    line = text.count("\n", 0, match.start(1)) + 1
                    location = file.relative_to(ios).as_posix()
                    violations.append(f"{location}:{line}: import of {module} is outside the layer boundary")

    if violations:
        print("\n".join(violations))
        return 1

    print("iOS module boundaries passed.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
