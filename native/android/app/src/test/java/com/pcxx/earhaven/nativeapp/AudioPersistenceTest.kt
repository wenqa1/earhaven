package com.pcxx.earhaven.nativeapp

import com.pcxx.earhaven.nativeapp.domain.ImportOutcome
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class AudioPersistenceTest {
    @Test
    fun contentIdentityIsIndependentOfReadChunkSize() {
        val content = "abc".toByteArray()
        val output = ByteArrayOutputStream()
        val singleByteInput = object : ByteArrayInputStream(content) {
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
                super.read(buffer, offset, minOf(length, 1))
        }
        val copied = copyAndDigest(singleByteInput, output)
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", copied.id)
        assertEquals(3L, copied.byteCount)
        assertArrayEquals(content, output.toByteArray())
        assertEquals(copied.id, copyAndDigest(ByteArrayInputStream(content), ByteArrayOutputStream()).id)
    }

    @Test
    fun interruptedOrEmptyCopiesCannotBecomeImportedRecords() {
        val output = ByteArrayOutputStream()
        var checks = 0
        assertThrows(InterruptedIOException::class.java) {
            copyAndDigest(ByteArrayInputStream(ByteArray(100_000)), output) { checks++ > 0 }
        }
        assertEquals(64 * 1024, output.size())
        assertThrows(IOException::class.java) {
            copyAndDigest(ByteArrayInputStream(byteArrayOf()), ByteArrayOutputStream())
        }
    }

    @Test
    fun pendingImportCleanupNeverClaimsUnmarkedOrRegisteredAudio() {
        val registered = setOf("a".repeat(64))
        val id = "b".repeat(64)

        assertEquals(".pending-$id.import", pendingImportMarkerName(id))
        assertEquals(id, pendingImportId(".pending-$id.import"))
        assertEquals(null, pendingImportId(".pending-user-recording.import"))
        assertEquals(true, shouldDeletePendingImport(id, registered))
        assertEquals(false, shouldDeletePendingImport("a".repeat(64), registered))
        assertEquals(false, shouldDeletePendingImport("user-recording", registered))
        assertEquals(true, isPendingImportPart("pending-123.part"))
        assertEquals(false, isPendingImportPart("user-recording.part"))
    }

    @Test
    fun completedResumeRestartsButAnExplicitEndSeekRemainsAtTheEnd() {
        assertEquals(0L, resumePosition(120_000, 120_000))
        assertEquals(0L, resumePosition(150_000, 120_000))
        assertEquals(0L, resumePosition(-10, 120_000))
        assertEquals(23_000L, resumePosition(23_000, 120_000))
        assertEquals(23_000L, resumePosition(23_000, 0))
        assertEquals(120_000L, boundedPosition(150_000, 120_000))
        assertEquals(0L, boundedPosition(-10, 120_000))
    }
}
