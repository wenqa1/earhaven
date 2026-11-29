package com.pcxx.earhaven.nativeapp

import java.io.IOException

internal enum class ImportOutcome {
    Imported,
    Restored,
    Duplicate,
    PermissionDenied,
    ReadFailed,
    EmptyFile,
    InvalidAudio,
    SaveFailed;

    val failed: Boolean
        get() = this != Imported && this != Restored && this != Duplicate
}

internal data class ImportItem(val name: String, val outcome: ImportOutcome)

internal data class ImportReport(
    val items: List<ImportItem>,
    val libraryRefreshFailed: Boolean = false,
    val batchId: Long = 0L,
) {
    val imported: Int = items.count { it.outcome == ImportOutcome.Imported || it.outcome == ImportOutcome.Restored }
    val duplicates: Int = items.count { it.outcome == ImportOutcome.Duplicate }
    val failed: Int = items.count { it.outcome.failed }
}

internal class ImportFileException(val outcome: ImportOutcome) : IOException()

internal fun importDisplayName(providedName: String?, ordinal: Int): String {
    val name = providedName?.trim()
    return name?.takeIf { candidate ->
        candidate.isNotEmpty() &&
            candidate.none { it == '/' || it == '\\' || it.isISOControl() } &&
            !(candidate.length >= 2 && candidate[0].isLetter() && candidate[1] == ':')
    } ?: "第 ${ordinal} 个文件"
}
