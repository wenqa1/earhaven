package com.earhaven.rebuild.appearance

import com.earhaven.rebuild.GlassFinish
import com.earhaven.rebuild.GlassTuning
import com.earhaven.rebuild.ThemeStyle
import com.earhaven.rebuild.finish
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GlassTuningTest {
    @Test fun disabledIsOpaqueWithoutBlurOrGleamForEveryStyle() {
        ThemeStyle.entries.forEach { style ->
            val disabled = GlassTuning(enabled = false, frost = 1f, highlight = 1f)
            assertEquals(GlassFinish(1f, 0f, 0f), disabled.finish(style))
        }
    }

    @Test fun frostAndHighlightAreIndependent() {
        ThemeStyle.entries.forEach { style ->
            val clear = GlassTuning(frost = 0f, highlight = 0f).finish(style)
            val frosted = GlassTuning(frost = 1f, highlight = 0f).finish(style)
            val lit = GlassTuning(frost = 1f, highlight = 1f).finish(style)
            assertTrue(frosted.opacity > clear.opacity)
            assertTrue(frosted.opacity <= 1f)
            assertEquals(0f, clear.blurDp, 0f)
            assertTrue(style == ThemeStyle.Minimal || frosted.blurDp > 0f)
            assertEquals(0f, frosted.edge, 0f)
            assertTrue(lit.edge > 0f)
            assertEquals(frosted, lit.copy(edge = 0f))
        }
    }

    @Test fun invalidValuesClampOrFallBackToDefaults() {
        ThemeStyle.entries.forEach { style ->
            assertEquals(
                GlassTuning(frost = 0f, highlight = 1f).finish(style),
                GlassTuning(frost = -20f, highlight = 9f).finish(style),
            )
            assertEquals(
                GlassTuning().finish(style),
                GlassTuning(frost = Float.NaN, highlight = Float.POSITIVE_INFINITY).finish(style),
            )
        }
    }

    @Test fun stylesHaveDistinctLevelsOfTranslucency() {
        val defaults = GlassTuning()
        val mist = defaults.finish(ThemeStyle.Mist)
        val record = defaults.finish(ThemeStyle.RecordRoom)
        val minimal = defaults.finish(ThemeStyle.Minimal)
        assertTrue(mist.opacity < record.opacity && record.opacity < minimal.opacity)
        assertTrue(mist.blurDp > record.blurDp && record.blurDp > minimal.blurDp)
        assertEquals(.45f, mist.edge, .001f)
    }
}
