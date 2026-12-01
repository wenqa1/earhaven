package com.lastwave.app.widget

import android.app.Application
import android.content.ComponentName
import com.google.common.truth.Truth.assertThat
import com.lastwave.app.MainShellActivity
import com.lastwave.app.data.download.TrackDownloadManager
import com.lastwave.app.data.download.viewDownloadsPendingIntent
import io.mockk.every
import io.mockk.mockk
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE, application = Application::class)
class StableAppEntryTest {
    @Test
    fun widgetAndDownloadsIntentsTargetThePermanentShell() {
        val context = RuntimeEnvironment.getApplication()
        val shell = ComponentName(context, MainShellActivity::class.java)
        val manager = mockk<TrackDownloadManager>()
        every { manager.context } returns context

        val widget = shadowOf(WidgetActions.openAppPending(context)).savedIntent
        val downloads = shadowOf(manager.viewDownloadsPendingIntent(1)).savedIntent

        assertThat(widget.component).isEqualTo(shell)
        assertThat(downloads.component).isEqualTo(shell)
        assertThat(downloads.action).isEqualTo(TrackDownloadManager.ACTION_VIEW_DOWNLOADS)
        assertThat(downloads.extras?.getString("navigate_to")).isEqualTo("downloads")
    }
}
