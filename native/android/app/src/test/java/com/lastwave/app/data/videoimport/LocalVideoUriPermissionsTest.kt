package com.lastwave.app.data.videoimport

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.content.Intent
import com.google.common.truth.Truth.assertThat
import com.lastwave.app.playback.MediaType
import com.lastwave.app.playback.PlayableTrack
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.io.File
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE, application = android.app.Application::class)
class LocalVideoUriPermissionsTest {
    @Test
    fun localVideoUriGrantRemainsWhileEitherQueueReferencesIt() {
        val root = File("build/tmp/local-video-uri-grant-${System.nanoTime()}").absoluteFile
        val contentResolver = mockk<ContentResolver>()
        every { contentResolver.persistedUriPermissions } returns emptyList()
        every { contentResolver.takePersistableUriPermission(any(), any()) } returns Unit
        every { contentResolver.releasePersistableUriPermission(any(), any()) } returns Unit
        val context = mockk<Context>()
        every { context.noBackupFilesDir } returns root
        every { context.contentResolver } returns contentResolver
        val permissions = LocalVideoUriPermissions(context)
        val uri = Uri.parse("content://example.test/video/7")
        val track = PlayableTrack(
            title = "Clip",
            artist = "Local video",
            playbackUrl = uri.toString(),
            mediaType = MediaType.LOCAL_VIDEO,
        )

        permissions.take(uri)
        permissions.updateActiveQueue(listOf(track))
        permissions.updateSavedQueue(listOf(track))
        permissions.release(uri)
        verify(exactly = 0) {
            contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

        permissions.updateActiveQueue(emptyList())
        permissions.release(uri)
        verify(exactly = 0) {
            contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

        permissions.updateSavedQueue(emptyList())
        permissions.release(uri)
        verify(exactly = 1) {
            contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        assertThat(LocalVideoUriGrantStore(File(root, "local-video-uri-grants")).load()).isEmpty()
    }

    @Test
    fun existingPersistedPermissionRemainsOwnedByItsExistingGrantOwner() {
        val contentResolver = mockk<ContentResolver>()
        every { contentResolver.persistedUriPermissions } returns listOf(mockk {
            every { uri } returns Uri.parse("content://example.test/video/8")
            every { isReadPermission } returns true
        })
        val context = mockk<Context>()
        every { context.noBackupFilesDir } returns File("build/tmp/local-video-uri-external-grant-${System.nanoTime()}").absoluteFile
        every { context.contentResolver } returns contentResolver
        val uri = Uri.parse("content://example.test/video/8")

        assertThat(LocalVideoUriPermissions(context).take(uri)).isFalse()

        verify(exactly = 0) { contentResolver.takePersistableUriPermission(any(), any()) }
        verify(exactly = 0) { contentResolver.releasePersistableUriPermission(any(), any()) }
    }
}
