package com.earhaven.rebuild

import org.junit.Assert.*
import org.junit.Test

class BuiltInLayoutDraftTest {
    @Test fun previewIsNotTheSameAsAppliedAndOnlyExplicitConfirmationCanCommit() {
        val installed = PlayerLayoutPreset.entries
        assertEquals(listOf("immersive", "compact", "lyrics-first"), installed.map { it.stored })
        val saved = PlayerLayoutSelection(PlayerLayoutPreset.Compact)
        val draft = BuiltInLayoutDraft.preview(PlayerLayoutPreset.LyricsFirst, saved.saved)
        assertEquals(BuiltInLayoutIntent.Preview, draft.intent)
        assertEquals(PlayerLayoutPreset.Compact, saved.visible)
        assertNull(saved.draft)
        val confirmed = checkNotNull(draft.confirmed(saved.saved))
        val applied = saved.preview(confirmed).apply()
        assertEquals(PlayerLayoutPreset.LyricsFirst, applied.saved)
        assertNull(applied.draft)
    }

    @Test fun alreadyAppliedPresetDoesNotNeedToBeWrittenAgain() {
        for (preset in PlayerLayoutPreset.entries) {
            val draft = BuiltInLayoutDraft.preview(preset, preset)
            assertTrue(draft.isCurrent(preset))
            assertNull(draft.confirmed(preset))
        }
    }

    @Test fun resettingAndDisablingReturnToDefaultWithoutRemovingAnyPreset() {
        val applied = PlayerLayoutPreset.Compact
        val restore = checkNotNull(BuiltInLayoutDraft.restore(applied))
        val disable = checkNotNull(BuiltInLayoutDraft.disable(applied, applied))
        assertEquals(BuiltInLayoutIntent.RestoreDefault, restore.intent)
        assertEquals(BuiltInLayoutIntent.Disable, disable.intent)
        assertEquals(PlayerLayoutPreset.Default, restore.confirmed(applied))
        assertEquals(PlayerLayoutPreset.Default, disable.confirmed(applied))
        assertNull(BuiltInLayoutDraft.disable(PlayerLayoutPreset.LyricsFirst, applied))
        assertNull(BuiltInLayoutDraft.disable(PlayerLayoutPreset.Default, PlayerLayoutPreset.Default))
        assertNull(BuiltInLayoutDraft.restore(PlayerLayoutPreset.Default))
        assertEquals(3, PlayerLayoutPreset.entries.size)
    }

    @Test fun aStaleDraftCannotReplaceAnInterveningLayoutChange() {
        val original = PlayerLayoutPreset.Compact
        val current = PlayerLayoutPreset.LyricsFirst
        val drafts = listOf(
            BuiltInLayoutDraft.preview(PlayerLayoutPreset.Default, original),
            checkNotNull(BuiltInLayoutDraft.restore(original)),
            checkNotNull(BuiltInLayoutDraft.disable(original, original)),
        )
        for (draft in drafts) {
            assertFalse(draft.isCurrent(current))
            assertNull(draft.confirmed(current))
        }
    }
}
