package com.pcxx.earhaven.nativeapp.domain

enum class ImportOutcome {
    Imported,
    Restored,
    Duplicate,
    PermissionDenied,
    ReadFailed,
    EmptyFile,
    InvalidAudio,
    NoAudio,
    TranscodeFailed,
    SaveFailed;

    val failed: Boolean
        get() = this != Imported && this != Restored && this != Duplicate
}

data class ImportItem(val name: String, val outcome: ImportOutcome)

data class ImportReport(
    val items: List<ImportItem>,
    val libraryRefreshFailed: Boolean = false,
    val batchId: Long = 0L,
) {
    val imported: Int = items.count { it.outcome == ImportOutcome.Imported || it.outcome == ImportOutcome.Restored }
    val duplicates: Int = items.count { it.outcome == ImportOutcome.Duplicate }
    val failed: Int = items.count { it.outcome.failed }
}
