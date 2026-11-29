package com.pcxx.earhaven.nativeapp

import com.pcxx.earhaven.nativeapp.domain.ImportItem
import com.pcxx.earhaven.nativeapp.domain.ImportOutcome
import com.pcxx.earhaven.nativeapp.domain.ImportReport
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class ImportReportTest {
    @Test
    fun countsRestoredCopiesAsSuccessfulInAMixedBatch() {
        val report = ImportReport(
            listOf(
                ImportItem("new.mp3", ImportOutcome.Imported),
                ImportItem("restored.mp3", ImportOutcome.Restored),
                ImportItem("duplicate.mp3", ImportOutcome.Duplicate),
                ImportItem("denied.mp3", ImportOutcome.PermissionDenied),
                ImportItem("unreadable.mp3", ImportOutcome.ReadFailed),
                ImportItem("empty.mp3", ImportOutcome.EmptyFile),
                ImportItem("invalid.mp3", ImportOutcome.InvalidAudio),
                ImportItem("unsaved.mp3", ImportOutcome.SaveFailed),
            ),
        )

        assertEquals(2, report.imported)
        assertEquals(1, report.duplicates)
        assertEquals(5, report.failed)
    }

    @Test
    fun preservesSpacesLanguagesAndExtensionInAValidDisplayName() {
        val displayName = "夜读 Café 01.m4a"
        assertEquals(displayName, importDisplayName(displayName, 1))
    }

    @Test
    fun usesAnOrdinalWhenADisplayNameIsMissingOrUnsafe() {
        val unsafeNames = listOf(
            null,
            "  ",
            "content://example.test/audio.m4a",
            "/music/audio.m4a",
            "music\\audio.m4a",
            "C:audio.m4a",
            "audio\ntrack.m4a",
            "audio\u007Ftrack.m4a",
        )

        unsafeNames.forEachIndexed { index, name ->
            val ordinal = index + 1
            assertEquals("第 $ordinal 个文件", importDisplayName(name, ordinal))
        }
    }

    @Test
    fun reportsPermissionDeniedWhenReadingRequiresAccess() {
        val input = object : InputStream() {
            override fun read(): Int = throw SecurityException("Access revoked")
        }

        val error = assertThrows(ImportFileException::class.java) {
            copyAndDigest(input, ByteArrayOutputStream())
        }
        assertEquals(ImportOutcome.PermissionDenied, error.outcome)
    }

    @Test
    fun reportsReadFailedWhenReadingThrowsAnIOException() {
        val input = object : InputStream() {
            override fun read(): Int = throw IOException("Read failed")
        }

        val error = assertThrows(ImportFileException::class.java) {
            copyAndDigest(input, ByteArrayOutputStream())
        }
        assertEquals(ImportOutcome.ReadFailed, error.outcome)
    }

    @Test
    fun preservesTheOutputIOExceptionForSaveFailureHandling() {
        val writeError = IOException("Write failed")
        val output = object : OutputStream() {
            override fun write(value: Int) {
                throw writeError
            }
        }

        val error = assertThrows(IOException::class.java) {
            copyAndDigest(ByteArrayInputStream(byteArrayOf(42)), output)
        }
        assertSame(writeError, error)
    }
}
