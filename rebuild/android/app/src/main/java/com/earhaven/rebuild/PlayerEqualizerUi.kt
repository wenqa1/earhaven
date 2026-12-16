package com.earhaven.rebuild

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Equalizer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.earhaven.rebuild.audio.AudioController
import com.earhaven.rebuild.audio.EqAvailability
import com.earhaven.rebuild.audio.EqPreset
import com.earhaven.rebuild.audio.EqSelection
import kotlin.math.roundToInt

@Composable
internal fun PlayerEqualizerButton(audio: AudioController, generation: Long, modifier: Modifier, tint: Color) {
    var open by remember(generation) { mutableStateOf(false) }
    val reading by audio.equalizerState.collectAsStateWithLifecycle()
    val availability = if (reading.generation == generation) reading.availability
        else if (reading.selection.bypass) EqAvailability.Bypassed else EqAvailability.WaitingForPlay
    val message = stringResource(when (availability) {
        EqAvailability.Bypassed -> R.string.eq_bypassed
        EqAvailability.WaitingForPlay -> R.string.eq_waiting
        EqAvailability.Applied -> R.string.eq_applied
        EqAvailability.Unavailable -> R.string.eq_unavailable
    })
    val title = stringResource(R.string.eq_title)
    IconButton(
        onClick = { open = true },
        modifier = modifier.size(48.dp).semantics { stateDescription = message },
    ) { Icon(Icons.Default.Equalizer, title, tint = tint) }
    if (!open) return

    var chosen by remember { mutableStateOf(reading.selection.preset) }
    var levels by remember { mutableStateOf(reading.selection.bands) }
    PlayerSoundDialog(
        onDismissRequest = { open = false },
        title = { Text(title) },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(message, style = MaterialTheme.typography.titleSmall)
                Text(stringResource(R.string.eq_current, stringResource(reading.selection.preset.eqLabel())),
                    style = MaterialTheme.typography.labelLarge)
                Text(stringResource(R.string.eq_hint), style = MaterialTheme.typography.bodyMedium)
                Column(Modifier.fillMaxWidth().selectableGroup()) {
                    for (preset in EqPreset.entries) {
                        val active = preset == chosen
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(
                                selected = active, role = Role.RadioButton, onClick = { chosen = preset },
                            ).padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            RadioButton(selected = active, onClick = null)
                            Text(stringResource(preset.eqLabel()), Modifier.weight(1f))
                        }
                    }
                }
                if (chosen == EqPreset.Manual) {
                    for ((index, label) in listOf(R.string.eq_bass, R.string.eq_low_mid, R.string.eq_mid,
                        R.string.eq_high_mid, R.string.eq_treble).withIndex()) {
                        val name = stringResource(label)
                        val value = stringResource(R.string.eq_db, levels[index])
                        Text("$name · $value", Modifier.clearAndSetSemantics {})
                        Slider(
                            value = levels[index].toFloat(),
                            onValueChange = { number ->
                                levels = levels.toMutableList().apply { this[index] = number.roundToInt().coerceIn(-6, 0) }
                            },
                            valueRange = -6f..0f,
                            steps = 5,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics {
                                contentDescription = name
                                stateDescription = value
                            },
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val selection = if (chosen == EqPreset.Manual) EqSelection.manual(levels) else EqSelection.preset(chosen)
                    selection?.let { audio.selectEqualizer(generation, it) }
                    open = false
                },
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text(stringResource(R.string.eq_apply)) }
        },
        dismissButton = {
            TextButton(
                onClick = { open = false }, modifier = Modifier.heightIn(min = 48.dp),
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurfaceVariant),
            ) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

private fun EqPreset.eqLabel(): Int = when (this) {
    EqPreset.Original -> R.string.eq_original
    EqPreset.NearEar -> R.string.eq_asmr
    EqPreset.SoftSibilance -> R.string.eq_soft_sibilance
    EqPreset.LateNightBass -> R.string.eq_night_bass
    EqPreset.VocalClarity -> R.string.eq_vocal
    EqPreset.Manual -> R.string.eq_manual
}
