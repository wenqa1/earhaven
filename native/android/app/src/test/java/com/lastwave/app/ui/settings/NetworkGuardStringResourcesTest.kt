package com.lastwave.app.ui.settings

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** #110: the cleartext guards surface a hand-written message in both locales. */
class NetworkGuardStringResourcesTest {
    private val keys = mapOf(
        "mod_addon_https_required" to "https://",
        "jam_secure_server_required" to "wss://",
        "playback_dash_https_required" to "https://",
    )

    @Test
    fun `every network guard message exists in English and Chinese`() {
        val english = readStrings("src/main/res/values/strings.xml")
        val chinese = readStrings("src/main/res/values-zh/strings.xml")

        for ((key, scheme) in keys) {
            assertThat(english).containsKey(key)
            assertThat(chinese).containsKey(key)
            assertThat(english.getValue(key)).contains(scheme)
            assertThat(chinese.getValue(key)).contains(scheme)
            assertThat(english.getValue(key)).isNotEqualTo(chinese.getValue(key))
        }
    }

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
