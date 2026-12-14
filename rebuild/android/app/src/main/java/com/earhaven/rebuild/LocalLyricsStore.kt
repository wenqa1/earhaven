package com.earhaven.rebuild

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.StandardCopyOption

internal const val MAX_LOCAL_LYRIC_BYTES = 256 * 1024

/** A provider may not know or report the size; enforce the bound on actual bytes. */
internal fun readBoundedLyrics(stream: InputStream): ByteArray {
    val result = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val remaining = MAX_LOCAL_LYRIC_BYTES + 1 - result.size()
        val count = stream.read(buffer, 0, minOf(remaining, buffer.size))
        if (count < 0) return result.toByteArray()
        if (count == 0) throw IOException("Could not finish reading lyrics")
        result.write(buffer, 0, count)
        if (result.size() > MAX_LOCAL_LYRIC_BYTES) throw IOException("Lyrics are too large")
    }
}

/** Private copies only, keyed by a stable local song ID and not included in backup. */
internal class LocalLyricsStore(private val directory: File) {
    private fun path(id: LocalTrackId) = directory.toPath().resolve("${id.value}.lrc")

    fun read(id: LocalTrackId): ByteArray? {
        val entry = path(id)
        if (Files.isSymbolicLink(directory.toPath()) || Files.isSymbolicLink(entry)) throw IOException("Invalid lyrics storage")
        return try {
            Files.newInputStream(entry, LinkOption.NOFOLLOW_LINKS).use(::readBoundedLyrics)
        } catch (_: NoSuchFileException) {
            null
        }
    }

    fun write(id: LocalTrackId, sanitizedUtf8: ByteArray) {
        require(sanitizedUtf8.size in 1..MAX_LOCAL_LYRIC_BYTES)
        val folder = directory.toPath()
        Files.createDirectories(folder)
        if (!Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS)) throw IOException("Invalid lyrics storage")
        val staged = Files.createTempFile(folder, "lyric-", ".pending")
        try {
            FileOutputStream(staged.toFile()).use { output ->
                output.write(sanitizedUtf8)
                output.fd.sync()
            }
            Files.move(staged, path(id), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            // A failed write or rename never replaces a confirmed copy.
            Files.deleteIfExists(staged)
        }
    }

    fun remove(id: LocalTrackId) {
        if (Files.isSymbolicLink(directory.toPath())) throw IOException("Invalid lyrics storage")
        Files.deleteIfExists(path(id))
    }
}
