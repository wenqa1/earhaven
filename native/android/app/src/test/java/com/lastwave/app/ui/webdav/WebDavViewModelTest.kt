package com.lastwave.app.ui.webdav

import androidx.lifecycle.viewModelScope
import com.google.common.truth.Truth.assertThat
import com.lastwave.app.data.webdav.WebDavConnectionInfo
import com.lastwave.app.data.webdav.WebDavEntry
import com.lastwave.app.data.webdav.WebDavFolder
import com.lastwave.app.data.webdav.WebDavPlaylist
import com.lastwave.app.data.webdav.WebDavRepository
import com.lastwave.app.playback.MusicPlayer
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WebDavViewModelTest {
    @Test
    fun returningFromARefreshingFolderCancelsTheRequestAndShowsItsParent() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val repository = mockk<WebDavRepository>()
        val root = "https://example.test/audio/".toHttpUrl()
        val child = WebDavEntry(requireNotNull(root.resolve("live/")), "Live", isFolder = true)
        val playlist = WebDavPlaylist("test-connection", "My audio")
        val rootFolder = WebDavFolder(playlist, root, listOf(child))
        val childFolder = WebDavFolder(playlist, child.url, emptyList())
        val cancelled = CompletableDeferred<Unit>()
        var stallChildRefresh = false
        coEvery { repository.savedConnection() } returns WebDavConnectionInfo(root.toString(), "", playlist)
        coEvery { repository.browse(null) } returns rootFolder
        coEvery { repository.browse(child.url) } coAnswers {
            if (stallChildRefresh) {
                try {
                    awaitCancellation()
                } finally {
                    cancelled.complete(Unit)
                }
            }
            childFolder
        }
        val viewModel = WebDavViewModel(repository, mockk<MusicPlayer>())
        try {
            runCurrent()
            viewModel.open(child)
            runCurrent()
            assertThat(viewModel.state.value.breadcrumbs).containsExactly(child)

            stallChildRefresh = true
            viewModel.refresh()
            runCurrent()
            assertThat(viewModel.state.value.busy).isTrue()
            viewModel.goUp()
            runCurrent()

            assertThat(cancelled.isCompleted).isTrue()
            assertThat(viewModel.state.value.folder).isEqualTo(rootFolder)
            assertThat(viewModel.state.value.breadcrumbs).isEmpty()
            assertThat(viewModel.state.value.busy).isFalse()
        } finally {
            viewModel.viewModelScope.cancel()
            Dispatchers.resetMain()
        }
    }
}
