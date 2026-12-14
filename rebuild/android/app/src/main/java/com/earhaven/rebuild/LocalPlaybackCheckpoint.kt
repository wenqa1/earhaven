package com.earhaven.rebuild

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

internal const val LOCAL_PLAYBACK_KEY = "localPlayback.v1"
internal const val CHECKPOINT_BYTES = 8 * 1024
internal const val CHECKPOINT_INTERVAL_MS = 15_000L
internal const val MAX_CHECKPOINT_DURATION_MS = 7 * 24 * 60 * 60 * 1_000L
private const val RESUME_END_MARGIN_MS = 1_000L
private val checkpointKeys = setOf("version", "trackIds", "currentId", "positionMs", "durationMs")

internal data class LocalPlaybackCheckpoint(
    val orderedIds: List<LocalTrackId>, val currentId: LocalTrackId,
    val positionMs: Long, val durationMs: Long,
) {
    fun forAvailable(available: Set<LocalTrackId>): LocalPlaybackCheckpoint? =
        if (currentId in available) copy(orderedIds = orderedIds.filter { it in available }) else null

    // Reject stale cues for changed files and cues that risk producing a natural EOF.
    fun verifiedPosition(actualDurationMs: Long): Long? {
        if (!valid() || actualDurationMs !in 1..MAX_CHECKPOINT_DURATION_MS) return null
        if (kotlin.math.abs(actualDurationMs - durationMs) > 1_000L) return null
        return positionMs.takeIf { it == 0L || it < actualDurationMs - RESUME_END_MARGIN_MS }
    }

    fun mergingParked(active: List<LocalTrackId>, parked: Set<LocalTrackId>): List<LocalTrackId> = buildList {
        val present = active.toSet()
        val remaining = active.iterator()
        orderedIds.forEach { id ->
            if (id in parked && id !in present) add(id)
            else if (remaining.hasNext()) add(remaining.next())
        }
        while (remaining.hasNext()) add(remaining.next())
    }

    fun valid(): Boolean = orderedIds.size in 1..MAX_LOCAL_TRACKS &&
        orderedIds.toSet().size == orderedIds.size && currentId in orderedIds &&
        durationMs in 1..MAX_CHECKPOINT_DURATION_MS && positionMs in 0L until durationMs
}

/** Caller serializes disk work. A malformed checkpoint never modifies the music library. */
internal class LocalPlaybackCheckpointStore(private val prefs: SharedPreferences) {
    private var blocked = false

    fun read(): LocalPlaybackCheckpoint? = runCatching {
        check(!blocked)
        if (!prefs.contains(LOCAL_PLAYBACK_KEY)) return@runCatching null
        val raw = checkNotNull(prefs.getString(LOCAL_PLAYBACK_KEY, null))
        require(raw.length <= CHECKPOINT_BYTES && raw.encodeToByteArray().size <= CHECKPOINT_BYTES)
        val parser = JSONTokener(raw)
        val root = parser.nextValue() as JSONObject
        require(parser.nextClean() == '\u0000' && root.get("version") == 1 && root.keys().asSequence().toSet() == checkpointKeys)
        val ids = root.getJSONArray("trackIds")
        require(ids.length() in 1..MAX_LOCAL_TRACKS)
        LocalPlaybackCheckpoint(
            List(ids.length()) { parseId(ids.get(it)) }, parseId(root.get("currentId")),
            number(root.get("positionMs")), number(root.get("durationMs")),
        ).also { require(it.valid()) }
    }.getOrElse { blocked = true; null }

    fun save(value: LocalPlaybackCheckpoint?): Boolean = runCatching {
        val previous = read()
        check(!blocked)
        if (previous == value) return@runCatching true
        val edit = prefs.edit()
        if (value == null) {
            edit.remove(LOCAL_PLAYBACK_KEY)
        } else {
            require(value.valid())
            val ids = JSONArray()
            value.orderedIds.forEach { ids.put(it.value) }
            val encoded = JSONObject().put("version", 1).put("trackIds", ids)
                .put("currentId", value.currentId.value).put("positionMs", value.positionMs)
                .put("durationMs", value.durationMs).toString()
            require(encoded.encodeToByteArray().size <= CHECKPOINT_BYTES)
            edit.putString(LOCAL_PLAYBACK_KEY, encoded)
        }
        val committed = runCatching { edit.commit() }.getOrDefault(false)
        if (!committed) blocked = true
        committed
    }.getOrDefault(false)

    private fun parseId(raw: Any): LocalTrackId = checkNotNull(LocalTrackId.parse(raw as String))
    private fun number(value: Any): Long = when (value) {
        is Int -> value.toLong()
        is Long -> value
        else -> error("Invalid checkpoint number")
    }
}

internal class LocalCheckpointThrottle {
    private var emitted = false
    private var last: LocalPlaybackCheckpoint? = null
    private var lastAt = 0L

    fun accept(value: LocalPlaybackCheckpoint?, nowMs: Long, force: Boolean = false): Boolean {
        if (emitted && value == last) return false
        val sameSource = value != null && value.currentId == last?.currentId && value.orderedIds == last?.orderedIds
        if (!force && emitted && sameSource && nowMs >= lastAt && nowMs - lastAt < CHECKPOINT_INTERVAL_MS) return false
        emitted = true
        last = value
        lastAt = nowMs
        return true
    }
}
