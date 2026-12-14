package com.earhaven.rebuild

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class LocalImportBatchTest {
    @Test fun preservesTheOrderOfUniqueLocatorsAndContinuesAfterNormalFailures() {
        val one = "content://one/document/same.mp3"
        val two = "content://two/document/same.mp3"
        val seen = mutableListOf<String>()
        val progress = mutableListOf<LocalImportProgress>()
        val report = runBlocking {
            runLocalImportBatch(listOf(one, two, one, "third", "fourth", "fifth"), { progress.add(it) }) {
                seen += it
                when (it) {
                    one -> LocalImportOutcome.Added
                    two -> LocalImportOutcome.Failed
                    "third" -> LocalImportOutcome.Existing
                    "fourth" -> LocalImportOutcome.AddedForSession
                    else -> LocalImportOutcome.Capacity
                }
            }
        }
        assertEquals(listOf(one, two, "third", "fourth", "fifth"), seen)
        assertEquals((0..5).map { LocalImportProgress(it, 5) }, progress)
        assertEquals(LocalImportReport(added = 2, existing = 1, failed = 1, capacity = 1, sessionOnly = 1), report)
    }

    @Test fun storageFailureKeepsTheCompletedPrefixAndDoesNotTouchTheSuffix() {
        val seen = mutableListOf<String>()
        val report = runBlocking {
            runLocalImportBatch(listOf("one", "two", "three", "four"), {}) {
                seen += it
                if (it == "one") LocalImportOutcome.Added else LocalImportOutcome.StorageFailed
            }
        }
        assertEquals(listOf("one", "two"), seen)
        assertEquals(LocalImportReport(added = 1, failed = 1, notProcessed = 2, storageBlocked = true), report)
    }

    @Test fun alreadyBlockedStorageCountsTheEntireBatchAsNotProcessed() {
        var attempts = 0
        val report = runBlocking {
            runLocalImportBatch(listOf("one", "two"), {}) {
                attempts++
                LocalImportOutcome.StorageBlocked
            }
        }
        assertEquals(1, attempts)
        assertEquals(LocalImportReport(notProcessed = 2, storageBlocked = true), report)
    }

    @Test fun stopDuringItemFinishesThisCommitAndKeepsThePrefix() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val seen = mutableListOf<String>()
        val progress = mutableListOf<LocalImportProgress>()
        var stop = false
        val task = async {
            runLocalImportBatch(listOf("first", "current", "last", "last"), { progress.add(it) }, { stop }) {
                seen += it
                if (it == "current") { entered.complete(Unit); finish.await() }
                LocalImportOutcome.Added
            }
        }
        entered.await()
        stop = true
        finish.complete(Unit)
        assertEquals(LocalImportReport(added = 2, notProcessed = 1, stopped = true), task.await())
        assertEquals(listOf("first", "current"), seen)
        assertEquals(LocalImportProgress(2, 3), progress.last())
    }

    @Test fun stopBeforeAnItemObtainsAccessCountsItAsUntouched() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val touched = mutableListOf<String>()
        var stop = false
        val task = async {
            runLocalImportBatch(listOf("one", "two"), {}, { stop }) { id ->
                entered.complete(Unit)
                release.await()
                if (stop) LocalImportOutcome.StoppedBeforeStart else {
                    touched += id
                    LocalImportOutcome.Added
                }
            }
        }
        entered.await()
        stop = true
        release.complete(Unit)
        assertEquals(LocalImportReport(notProcessed = 2, stopped = true), task.await())
        assertEquals(emptyList<String>(), touched)
    }

    @Test fun stopOnLastCommitDoesNotMislabelCompletionOrHideDiskFailure() = runBlocking {
        var stop = false
        val complete = runLocalImportBatch(listOf("one"), {}, { stop }) {
            stop = true
            LocalImportOutcome.Added
        }
        assertEquals(LocalImportReport(added = 1), complete)
        stop = false
        val failed = runLocalImportBatch(listOf("one", "two"), {}, { stop }) {
            stop = true
            LocalImportOutcome.StorageFailed
        }
        assertEquals(LocalImportReport(failed = 1, notProcessed = 1, storageBlocked = true), failed)
    }
}
