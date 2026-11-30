package com.pcxx.earhaven.nativeapp

import com.pcxx.earhaven.nativeapp.domain.CoverMode
import com.pcxx.earhaven.nativeapp.domain.ImportOutcome
import java.io.File
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VideoImportFilesTest {
    @get:Rule
    val workspace = TemporaryFolder()

    @Test
    fun frameSamplingFollowsTheConfiguredOrderAndStaysWithinTheVideo() {
        assertEquals(
            listOf(1_000L, 3_000L, 5_000L, 8_000L, 11_000L, 14_000L, 17_000L, 10_000L),
            videoFramePositions(20_000L),
        )
        assertEquals(listOf(0L), videoFramePositions(1L))
        assertEquals(listOf(0L), videoFramePositions(0L))
        assertEquals(listOf(400L, 1_200L, 2_000L, 3_200L, 4_400L, 5_600L, 6_800L, 7_999L), videoFramePositions(8_000L))
        assertTrue(videoFramePositions(10_000L).all { it in 0L until 10_000L })
    }

    @Test
    fun autoCoverRejectsBlackAndUniformFrames() {
        assertFalse(isAutoCoverCandidate(IntArray(100)))
        assertFalse(isAutoCoverCandidate(IntArray(100) { 185 }))
        assertFalse(isAutoCoverCandidate(IntArray(100) { if (it < 5) 220 else 0 }))
        assertTrue(isAutoCoverCandidate(IntArray(100) { if (it % 2 == 0) 80 else 160 }))
    }

    @Test
    fun selectedFrameIsVerifiedAndStillCanChooseAFrameAutoSkipped() {
        val files = files()
        val blackFrame = files.frame(500).apply { writeText("black fixture") }
        val autoFrame = files.frame(1_500).apply { writeText("auto fixture") }
        val positions = listOf(500L, 1_500L)
        files.writeAutoFrame(1_500L)

        assertEquals(ResolvedVideoCover(autoFrame, CoverMode.AUTO, null), files.resolveCover(VideoCoverSelection.Auto, positions))
        assertEquals(ResolvedVideoCover(blackFrame, CoverMode.FRAME, 500), files.resolveCover(VideoCoverSelection.Frame(500), positions))
        assertEquals(ImportOutcome.SaveFailed, assertThrows(VideoImportException::class.java) {
            files.resolveCover(VideoCoverSelection.Frame(42), positions)
        }.outcome)

        files.writeAutoFrame(null)
        assertEquals(null, files.resolveCover(VideoCoverSelection.Auto, positions))
    }

    @Test
    fun failedCoverReplacementRetainsThePreviouslyConfirmedStagedImage() {
        val files = files()
        files.customCover.writeImportFile { it.write("first cover".toByteArray()) }
        assertThrows(IOException::class.java) {
            files.customCover.writeImportFile {
                it.write("partial cover".toByteArray())
                throw IOException("Test interruption")
            }
        }

        assertEquals("first cover", files.customCover.readText())
        assertFalse(File(files.directory, "custom.jpg.part").exists())
        files.customCover.writeImportFile { it.write("second cover".toByteArray()) }
        assertEquals("second cover", files.customCover.readText())
        assertEquals(ResolvedVideoCover(files.customCover, CoverMode.CUSTOM, null), files.resolveCover(VideoCoverSelection.Custom, emptyList()))
    }

    @Test
    fun jobWorkspaceRejectsAnythingOtherThanACanonicalUuid() {
        assertThrows(IllegalArgumentException::class.java) {
            VideoImportFiles.inWorkspace(workspace.root, "../other-user-file")
        }
    }

    private fun files() = VideoImportFiles.inWorkspace(workspace.root, "4bfbde89-4e55-43ae-9247-642a01c99857")
        .also { it.createDirectory() }
}
