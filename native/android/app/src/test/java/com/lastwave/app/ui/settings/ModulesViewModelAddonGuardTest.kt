package com.lastwave.app.ui.settings

import android.content.Context
import androidx.lifecycle.viewModelScope
import com.google.common.truth.Truth.assertThat
import com.lastwave.app.R
import com.lastwave.app.data.addon.AddonHealth
import com.lastwave.app.data.local.HttpAddonConfig
import com.lastwave.app.data.local.SettingsPreferences
import com.lastwave.app.data.lossless.LosslessMusicApi
import com.lastwave.app.data.lossless.NativeSecrets
import com.lastwave.app.data.plugin.ModuleManager
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.unmockkAll
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

/**
 * #110: the addon settings screen rejects a cleartext address with the
 * localized "https required" message instead of saving an unusable addon.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ModulesViewModelAddonGuardTest {
    private val context = mockk<Context>()
    private val moduleManager = mockk<ModuleManager>(relaxed = true)
    private val settingsPreferences = mockk<SettingsPreferences>(relaxed = true)
    private val nativeSecrets = mockk<NativeSecrets>(relaxed = true)
    private val losslessMusicApi = mockk<LosslessMusicApi>(relaxed = true)
    private val addons = MutableStateFlow<List<HttpAddonConfig>>(emptyList())
    private lateinit var viewModel: ModulesViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        every { context.getString(R.string.mod_addon_https_required) } returns HTTPS_REQUIRED_MESSAGE
        every { settingsPreferences.addonUrl } returns MutableStateFlow(null)
        every { settingsPreferences.addonName } returns MutableStateFlow(null)
        every { settingsPreferences.addonEnabled } returns MutableStateFlow(true)
        every { settingsPreferences.httpAddons } returns addons
        viewModel = ModulesViewModel(moduleManager, settingsPreferences, nativeSecrets, losslessMusicApi, context)
    }

    @After
    fun tearDown() {
        viewModel.viewModelScope.cancel()
        Dispatchers.resetMain()
        unmockkAll()
    }

    @Test
    fun savingCleartextAddonShowsLocalizedHttpsRequiredMessage() {
        viewModel.saveAddon("http://addon.example.test/a/fixture-token")

        assertThat(viewModel.notice.value).isEqualTo(HTTPS_REQUIRED_MESSAGE)
        assertThat(viewModel.notice.value).contains("https://")
        coVerify(exactly = 0) { settingsPreferences.addHttpAddon(any(), any()) }
        coVerify(exactly = 0) { settingsPreferences.updateHttpAddon(any(), any(), any()) }
    }

    @Test
    fun testingSavedCleartextAddonReportsRejectedHealth() {
        addons.value = listOf(
            HttpAddonConfig(
                id = "fixture",
                url = "http://addon.example.test/a/fixture-token",
                name = "Fixture",
                enabled = true,
            )
        )

        viewModel.testAddon("fixture")

        assertThat(viewModel.notice.value).isEqualTo("Fixture: $HTTPS_REQUIRED_MESSAGE")
        assertThat(viewModel.addonHealthMap.value["fixture"])
            .isEqualTo(AddonHealth.Rejected(HTTPS_REQUIRED_MESSAGE))
    }

    private companion object {
        const val HTTPS_REQUIRED_MESSAGE = "Addon URL must start with https://"
    }
}
