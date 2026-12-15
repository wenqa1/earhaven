package com.earhaven.rebuild

internal enum class BuiltInLayoutIntent { Preview, RestoreDefault, Disable }

internal class BuiltInLayoutDraft private constructor(
    val preset: PlayerLayoutPreset,
    val intent: BuiltInLayoutIntent,
    private val originallyApplied: PlayerLayoutPreset,
) {
    fun isCurrent(applied: PlayerLayoutPreset): Boolean = originallyApplied == applied

    // Only the confirm button consumes this result. Opening or closing a local sketch is read-only.
    fun confirmed(applied: PlayerLayoutPreset): PlayerLayoutPreset? =
        preset.takeIf { it != applied && isCurrent(applied) }

    companion object {
        fun preview(preset: PlayerLayoutPreset, applied: PlayerLayoutPreset): BuiltInLayoutDraft =
            BuiltInLayoutDraft(preset, BuiltInLayoutIntent.Preview, applied)

        fun restore(applied: PlayerLayoutPreset): BuiltInLayoutDraft? =
            fallback(applied, BuiltInLayoutIntent.RestoreDefault)

        fun disable(preset: PlayerLayoutPreset, applied: PlayerLayoutPreset): BuiltInLayoutDraft? =
            if (preset == applied) fallback(applied, BuiltInLayoutIntent.Disable) else null

        private fun fallback(applied: PlayerLayoutPreset, intent: BuiltInLayoutIntent): BuiltInLayoutDraft? =
            if (applied == PlayerLayoutPreset.Default) null
            else BuiltInLayoutDraft(PlayerLayoutPreset.Default, intent, applied)
    }
}
