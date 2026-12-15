package com.earhaven.rebuild

import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test

class PortableBackupReviewTest {
    private val ref = "pending-local:00000000-0000-4000-8000-000000000001"
    private val secret = "SYNTHETIC_ONLY_DO_NOT_DISPLAY"

    private fun file(offline: String = "") =
        """{"type":"earhaven-backup","schemaVersion":11,"createdAt":0,"appVersion":"fixture","prefs":{"strings":{"unused":"$secret"}},"playlists":[]$offline}"""

    private fun run(json: String): PortableBackupReview =
        readPortableBackupReview({ json.byteInputStream() }, {})

    @Test fun onlyCountsSurviveAndMissingIsNotZero() {
        val supplied = ""","localOffline":{"library":{"likedUrls":["$ref","$ref"],"playlists":[{"id":"one","name":"$secret","trackUrls":["$ref"]}]}}"""
        val result = run(file(supplied)) as PortableBackupReview.Summary
        assertEquals(1, result.favoriteTracks)
        assertEquals(1, result.offlinePlaylists)
        assertEquals(0, result.customPlaylists)
        assertTrue(result.offlineSectionSupplied)
        assertFalse(result.toString().contains(secret))
        assertFalse(result.toString().contains(ref))

        val noOffline = run(file()) as PortableBackupReview.Summary
        val noFields = run(file(""","localOffline":{"library":{}}""")) as PortableBackupReview.Summary
        val empty = run(file(""","localOffline":{"library":{"likedUrls":[],"playlists":[]}}""")) as PortableBackupReview.Summary
        assertFalse(noOffline.offlineSectionSupplied)
        assertTrue(noFields.offlineSectionSupplied)
        assertNull(noFields.favoriteTracks)
        assertNull(noFields.offlinePlaylists)
        assertEquals(0, empty.favoriteTracks)
        assertEquals(0, empty.offlinePlaylists)
    }

    @Test fun separatesPlaylistMirrorWithSkippedBuiltIns() {
        val result = run("""{"type":"earhaven-playlists","schemaVersion":4,"updatedAtMillis":0,"playlists":[
            {"id":1,"title":"$secret","subtitle":"","mode":"custom","tracks":[],"createdAtMillis":0},
            {"id":2,"title":"$secret","subtitle":"","mode":"local","tracks":[],"createdAtMillis":0}
        ]}""") as PortableBackupReview.Summary
        assertEquals(PortableMatchFormat.PLAYLIST_MIRROR_V4, result.format)
        assertEquals(1, result.customPlaylists)
        assertEquals(1, result.skippedPlaylists)
        assertFalse(result.offlineSectionSupplied)
    }

    @Test fun bytesAreBoundedWithoutLengthClaimsAndStreamsAreClosed() {
        val limit = PortablePreviewDecoder.MAX_BYTES
        val bytes = file().padEnd(limit, ' ').encodeToByteArray()
        val exact = ObservedStream(bytes)
        assertTrue(readPortableBackupReview({ exact }, {}) is PortableBackupReview.Summary)
        assertEquals(limit, exact.used)
        assertTrue(exact.closed)
        val over = ObservedStream(bytes + ByteArray(32))
        assertEquals(PortableBackupReview.Unavailable.Limit, readPortableBackupReview({ over }, {}))
        assertEquals(limit + 1, over.used)
        assertTrue(over.closed)
    }

    @Test fun malformedUnsupportedAndUnavailableRemainDistinct() {
        assertEquals(PortableBackupReview.Unavailable.Invalid, run("{["))
        assertEquals(PortableBackupReview.Unavailable.Unsupported, run(file().replace("11,", "12,")))
        assertEquals(PortableBackupReview.Unavailable.Read, readPortableBackupReview({ null }, {}))
        assertEquals(PortableBackupReview.Unavailable.Read, readPortableBackupReview({ throw SecurityException(secret) }, {}))
        assertEquals(PortableBackupReview.Unavailable.Read, readPortableBackupReview({ throw IllegalArgumentException(secret) }, {}))
        val failure = ObservedStream(ByteArray(0), fail = true)
        assertEquals(PortableBackupReview.Unavailable.Read, readPortableBackupReview({ failure }, {}))
        assertTrue(failure.closed)
    }

    @Test fun cancellationClosesWithoutReturningAnyPreview() {
        val stream = ObservedStream(file().encodeToByteArray())
        assertThrows(CancellationException::class.java) {
            readPortableBackupReview({ stream }, { if (stream.used > 0) throw CancellationException() })
        }
        assertTrue(stream.closed)
        var opened = false
        assertThrows(CancellationException::class.java) {
            readPortableBackupReview({ opened = true; stream }, { throw CancellationException() })
        }
        assertFalse(opened)
    }

    @Test fun zeroLengthProviderReadDoesNotSpinOrChangeBytes() {
        val stream = ObservedStream(file().encodeToByteArray(), zeroOnce = true)
        assertTrue(readPortableBackupReview({ stream }, {}) is PortableBackupReview.Summary)
        assertTrue(stream.closed)
    }

    private class ObservedStream(
        private val bytes: ByteArray,
        private val fail: Boolean = false,
        private var zeroOnce: Boolean = false,
    ) : InputStream() {
        var used = 0
            private set
        var closed = false
            private set

        override fun read(): Int = if (used == bytes.size) -1 else bytes[used++].toInt() and 255
        override fun read(dst: ByteArray, start: Int, length: Int): Int {
            if (fail) throw IOException("synthetic")
            if (zeroOnce) { zeroOnce = false; return 0 }
            if (used == bytes.size) return -1
            val count = minOf(length, bytes.size - used)
            bytes.copyInto(dst, start, used, used + count)
            used += count
            return count
        }
        override fun close() { closed = true }
    }
}
