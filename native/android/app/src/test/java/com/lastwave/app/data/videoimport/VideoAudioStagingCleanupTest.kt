package com.lastwave.app.data.videoimport

import com.google.common.truth.Truth.assertThat
import java.nio.file.Files
import org.junit.Test

class VideoAudioStagingCleanupTest {
    @Test
    fun `deletes stale staging files and keeps recent and unrelated files`() {
        val cacheDir = Files.createTempDirectory("video-audio-cleanup").toFile()
        try {
            val now = 10L * 24 * 60 * 60 * 1000
            val stalePart = cacheDir.resolve("video-audio-stale.part").apply {
                writeText("partial")
                setLastModified(now - 25L * 60 * 60 * 1000)
            }
            val recentPart = cacheDir.resolve("video-audio-recent.part").apply {
                writeText("partial")
                setLastModified(now)
            }
            val unrelatedPart = cacheDir.resolve("other.part").apply {
                writeText("keep")
                setLastModified(now - 25L * 60 * 60 * 1000)
            }

            assertThat(cleanupStaleVideoAudioStagingFiles(cacheDir, now)).isEqualTo(1)
            assertThat(stalePart.exists()).isFalse()
            assertThat(recentPart.exists()).isTrue()
            assertThat(unrelatedPart.exists()).isTrue()
        } finally {
            cacheDir.deleteRecursively()
        }
    }
}