package com.lastwave.app.ui.player

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class AccessibilityStringResourcesTest {
    private val newKeys = listOf(
        "earhaven_timer_set_announce",
        "earhaven_timer_cancelled_announce",
        "earhaven_timer_finished_announce",
        "earhaven_mini_open",
        "earhaven_mini_close",
        "player_video_close_cd",
        "player_seek_back_10_cd",
        "player_seek_forward_10_cd",
        "player_video_exit_fullscreen",
        "player_video_play_music_cd",
        "player_video_minimize_cd",
        "player_video_choose_cd",
        "player_incoming_artwork_cd",
        "player_current_artwork_cd",
        "automix_close_cd",
        "player_cast_cd",
        "earhaven_youtube_like_add",
        "earhaven_youtube_like_remove",
    )

    @Test
    fun `every new accessibility string exists in both locales`() {
        val english = readStrings("src/main/res/values/earhaven_strings.xml")
        val chinese = readStrings("src/main/res/values-zh/earhaven_strings.xml")

        for (key in newKeys) {
            assertThat(english).containsKey(key)
            assertThat(chinese).containsKey(key)
            assertThat(english.getValue(key)).isNotEmpty()
            assertThat(chinese.getValue(key)).isNotEmpty()
        }
    }

    @Test
    fun `the timer announcement keeps its placeholder in both locales`() {
        val english = readStrings("src/main/res/values/earhaven_strings.xml")
        val chinese = readStrings("src/main/res/values-zh/earhaven_strings.xml")

        assertThat(countPlaceholders(english.getValue("earhaven_timer_set_announce"))).isEqualTo(1)
        assertThat(countPlaceholders(chinese.getValue("earhaven_timer_set_announce"))).isEqualTo(1)
    }

    private fun countPlaceholders(value: String): Int = Regex("%\\d+\\\$s").findAll(value).count()

    private fun readStrings(path: String): Map<String, String> {
        val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File(path))
        val nodes = document.getElementsByTagName("string")
        return buildMap {
            for (index in 0 until nodes.length) {
                val element = nodes.item(index) as Element
                put(element.getAttribute("name"), element.textContent)
            }
        }
    }
}