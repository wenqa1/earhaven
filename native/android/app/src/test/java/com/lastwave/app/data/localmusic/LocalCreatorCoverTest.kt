package com.lastwave.app.data.localmusic

import android.app.Application
import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import com.google.common.truth.Truth.assertThat
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.net.URI
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE, application = Application::class)
class LocalCreatorCoverTest {
    @get:Rule val temp = TemporaryFolder()

    private val resolver = mockk<ContentResolver>()
    private val image = Uri.parse("content://cover.test/image")
    private val png = Base64.getDecoder().decode(
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGNQaDgAAAIkAWHdFJqQAAAAAElFTkSuQmCC",
    )

    @Test
    fun slowCoverReadLeavesReferencesAvailableAndDoesNotResurrectDeletedCreator() = runBlocking {
        val repo = repository()
        val creator = repo.createCategory(LocalCategoryKind.CREATOR, "Creator")
        val song = "/local/original.mp3"
        repo.createPlaylist("References", listOf(song))
        val reading = CompletableDeferred<Unit>()
        val resume = CountDownLatch(1)
        every { resolver.openInputStream(image) } returns object : FilterInputStream(png.inputStream()) {
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                reading.complete(Unit)
                if (!resume.await(15, TimeUnit.SECONDS)) throw IOException("Test did not release the image read")
                return super.read(b, off, len)
            }
        }

        val update = async { runCatching { repo.setCreatorCover(creator, image) } }
        try {
            withTimeout(5_000) {
                reading.await()
                assertThat(repo.withTrackUrls { it }).containsExactly(song)
                repo.deleteCategory(creator)
            }
        } finally {
            resume.countDown()
        }

        assertThat(update.await().exceptionOrNull()).isInstanceOf(IllegalArgumentException::class.java)
        assertThat(repo.categories.value.groups.map { it.id }).doesNotContain(creator)
        assertThat(File(temp.root, "files/local_music/creator_covers").listFiles().orEmpty()).isEmpty()
        assertThat(File(temp.root, "cache").listFiles().orEmpty()).isEmpty()
    }

    @Test
    fun failedCoverCommitKeepsPreviousCoverAndCleansStagedFile() = runBlocking {
        val repo = repository()
        val creator = repo.createCategory(LocalCategoryKind.CREATOR, "Creator")
        every { resolver.openInputStream(image) } answers { png.inputStream() }
        repo.setCreatorCover(creator, image)
        val oldUri = requireNotNull(repo.categories.value.groups.single { it.id == creator }.coverUri)
        val oldImage = File(URI(oldUri))
        assertThat(File(temp.root, "files/local_music/offline_library.json.tmp").mkdir()).isTrue()

        val error = runCatching { repo.setCreatorCover(creator, image) }.exceptionOrNull()

        assertThat(error).isInstanceOf(IOException::class.java)
        assertThat(repo.categories.value.groups.single { it.id == creator }.coverUri).isEqualTo(oldUri)
        assertThat(oldImage.readBytes()).isEqualTo(png)
        assertThat(oldImage.parentFile.listFiles().orEmpty()).asList().containsExactly(oldImage)
        assertThat(File(temp.root, "cache").listFiles().orEmpty()).isEmpty()
    }

    private fun repository(): LocalOfflineRepository {
        val context = mockk<Context>()
        every { context.filesDir } returns temp.newFolder("files")
        every { context.cacheDir } returns temp.newFolder("cache")
        every { context.contentResolver } returns resolver
        return LocalOfflineRepository(context)
    }
}
