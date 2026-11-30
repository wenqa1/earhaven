package com.pcxx.earhaven.nativeapp

import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/** An empty record takes precedence over the legacy preferences after cancellation. */
internal class SleepTimerDeadlineFile(private val path: Path) {
    fun load(legacyCountdown: () -> SleepCountdown?): SleepCountdown? {
        val record = try {
            String(Files.readAllBytes(path), Charsets.UTF_8)
        } catch (_: NoSuchFileException) {
            return legacyCountdown()
        } catch (_: IOException) {
            return null
        }
        val deadlineMs = record.substringBefore('\n').toLongOrNull()?.takeIf { it > 0L } ?: return null
        val minutes = record.substringAfter('\n', "").trim().toIntOrNull()?.takeIf { it in 1..180 }
        return SleepCountdown(deadlineMs, minutes)
    }

    fun save(countdown: SleepCountdown?): Boolean {
        val record = countdown?.let { "${it.deadlineMs}\n${it.minutes ?: 0}\n" }.orEmpty()
        return try {
            val pending = Files.createTempFile(path.parent, "sleep-timer-", ".tmp")
            try {
                FileOutputStream(pending.toFile()).use { output ->
                    output.write(record.toByteArray(Charsets.UTF_8))
                    output.fd.sync()
                }
                Files.move(pending, path, ATOMIC_MOVE, REPLACE_EXISTING)
            } finally {
                Files.deleteIfExists(pending)
            }
            true
        } catch (_: IOException) {
            false
        }
    }
}
