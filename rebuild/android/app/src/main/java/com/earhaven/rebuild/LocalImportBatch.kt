package com.earhaven.rebuild

internal enum class LocalImportOutcome {
    Added, AddedForSession, Existing, Failed, Capacity, StorageFailed, StorageBlocked, StoppedBeforeStart,
}

internal data class LocalImportProgress(val processed: Int, val total: Int)
internal data class LocalImportReport(
    val added: Int = 0,
    val existing: Int = 0,
    val failed: Int = 0,
    val capacity: Int = 0,
    val notProcessed: Int = 0,
    val sessionOnly: Int = 0,
    val storageBlocked: Boolean = false,
    val stopped: Boolean = false,
) {
    fun record(outcome: LocalImportOutcome): LocalImportReport = when (outcome) {
        LocalImportOutcome.Added -> copy(added = added + 1)
        LocalImportOutcome.AddedForSession -> copy(added = added + 1, sessionOnly = sessionOnly + 1)
        LocalImportOutcome.Existing -> copy(existing = existing + 1)
        LocalImportOutcome.Failed -> copy(failed = failed + 1)
        LocalImportOutcome.StorageFailed -> copy(failed = failed + 1, storageBlocked = true)
        LocalImportOutcome.Capacity -> copy(capacity = capacity + 1)
        LocalImportOutcome.StorageBlocked -> copy(notProcessed = notProcessed + 1, storageBlocked = true)
        LocalImportOutcome.StoppedBeforeStart -> copy(notProcessed = notProcessed + 1, stopped = true)
    }
}

/** Exact duplicate locators in the picker result are processed once, in picker order. */
internal suspend fun runLocalImportBatch(
    locators: List<String>,
    onProgress: (LocalImportProgress) -> Unit,
    shouldStop: () -> Boolean = { false },
    importOne: suspend (String) -> LocalImportOutcome,
): LocalImportReport {
    val unique = locators.distinct()
    var report = LocalImportReport()
    onProgress(LocalImportProgress(0, unique.size))
    unique.forEachIndexed { index, locator ->
        if (shouldStop()) return report.copy(notProcessed = unique.size - index, stopped = true)
        val outcome = importOne(locator)
        report = report.record(outcome)
        if (outcome == LocalImportOutcome.StorageBlocked || outcome == LocalImportOutcome.StoppedBeforeStart) {
            // This item never started; don't count it as processed.
            return report.copy(notProcessed = report.notProcessed + unique.lastIndex - index)
        }
        onProgress(LocalImportProgress(index + 1, unique.size))
        if (outcome == LocalImportOutcome.StorageFailed) {
            // Preserve the truthful failed item and do not obtain any new grants for the suffix.
            return report.copy(notProcessed = report.notProcessed + unique.lastIndex - index)
        }
    }
    return report
}
