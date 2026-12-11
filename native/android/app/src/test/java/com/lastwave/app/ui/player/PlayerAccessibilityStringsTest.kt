package com.lastwave.app.ui.player

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * #82: the new TalkBack strings must exist in both shipped locales. Robolectric
 * resolves resources against the AGP binary tables, not the res/ folder, so the
 * source of truth here is the XML the build packages.
 */
class PlayerAccessibilityStringsTest {

    private fun strings(locale: String, fileName: String = "earhaven_strings.xml"): Map<String, String> {
        val directory = if (locale == "en") "values" else "values-$locale"
        val file = File("src/main/res/$directory/$fileName")
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).documentElement
        val nodes = root.getElementsByTagName("string")
        return buildMap {
            for (index in 0 until nodes.length) {
                val element = nodes.item(index) as Element
                put(element.getAttribute("name"), element.textContent)
            }
        }
    }

    @Test
    fun englishStringsArePresent() {
        val english = strings("en")
        assertThat(strings("en", "strings.xml")["playback_track_unavailable"])
            .isEqualTo("This track can’t be played right now.")
        assertThat(english["player_buffering_cd"]).isEqualTo("Loading")
        assertThat(english["player_row_menu_cd"]).isEqualTo("Menu for %1\$s")
        assertThat(english["player_seek_cd"]).isEqualTo("Playback position")
        assertThat(english["player_seek_state"]).isEqualTo("%1\$s / %2\$s")
        assertThat(english["player_duration_unknown"]).isEqualTo("Unknown duration")
        assertThat(english["earhaven_player_quality_open"]).isEqualTo("Open audio quality options")
    }

    @Test
    fun chineseStringsArePresent() {
        val chinese = strings("zh")
        assertThat(strings("zh", "strings.xml")["playback_track_unavailable"])
            .isEqualTo("此歌曲暂时无法播放。")
        assertThat(chinese["player_buffering_cd"]).isEqualTo("加载中")
        assertThat(chinese["player_row_menu_cd"]).isEqualTo("%1\$s 的菜单")
        assertThat(chinese["player_seek_cd"]).isEqualTo("播放进度")
        assertThat(chinese["player_seek_state"]).isEqualTo("%1\$s / %2\$s")
        assertThat(chinese["player_duration_unknown"]).isEqualTo("时长未知")
        assertThat(chinese["earhaven_player_quality_open"]).isEqualTo("打开音质选项")
    }

    @Test
    fun englishAndChineseDefineTheSamePlayerKeys() {
        val keys = strings("en").keys.filter { it.startsWith("player_") || it.startsWith("earhaven_player_") }
        assertThat(strings("zh").keys).containsAtLeastElementsIn(keys)
    }

    @Test
    fun chineseOverridesMaterialSheetLabels() {
        val file = File("src/main/res/values-zh/strings.xml")
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).documentElement
        val nodes = root.getElementsByTagName("string")
        val overrides = buildMap {
            for (index in 0 until nodes.length) {
                val element = nodes.item(index) as Element
                put(element.getAttribute("name"), element.textContent)
            }
        }
        assertThat(overrides["close_sheet"]).isEqualTo("关闭面板")
        assertThat(overrides["m3c_bottom_sheet_drag_handle_description"]).isEqualTo("拖动柄")
        assertThat(overrides["m3c_bottom_sheet_dismiss_description"]).isEqualTo("关闭面板")
    }
}
