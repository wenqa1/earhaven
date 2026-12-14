package com.earhaven.rebuild

import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

internal const val LOCAL_USER_TAGS_KEY = "localUserTags.v1"
private const val MAX_ENCODED_TAGS_BYTES = 1_600_000

/** Private catalog adjunct only; this codec is not a legacy backup importer. */
internal object LocalUserTagCodec {
    fun parse(raw: String): LocalTagSnapshot {
        checkSize(raw)
        val tokener = JSONTokener(raw)
        val root = tokener.nextValue() as JSONObject
        require(tokener.nextClean() == '\u0000' && root.get("version") == LOCAL_TAG_SCHEMA_VERSION)
        root.expect("version", "tags", "tracks")
        val tagRows = root.getJSONArray("tags")
        val trackRows = root.getJSONArray("tracks")
        require(tagRows.length() <= MAX_LOCAL_USER_TAGS && trackRows.length() <= MAX_LOCAL_TAGGED_TRACKS)
        val tags = List(tagRows.length()) { index ->
            val row = tagRows.getJSONObject(index)
            row.expect("id", "name")
            LocalUserTag(LocalUserTagId(uuid((row.get("id") as String))), (row.get("name") as String))
        }
        val tracks = linkedMapOf<LocalTrackId, LocalTrackOrganization>()
        for (index in 0 until trackRows.length()) {
            val row = trackRows.getJSONObject(index)
            row.expect("id", "creatorId", "tagIds")
            val id = checkNotNull(LocalTrackId.parse((row.get("id") as String)))
            check(id !in tracks)
            val creator = if (row.isNull("creatorId")) null else LocalCreatorId(uuid((row.get("creatorId") as String)))
            val members = row.getJSONArray("tagIds")
            require(members.length() <= MAX_LOCAL_USER_TAGS)
            val set = List(members.length()) { LocalUserTagId(uuid((members.get(it) as String))) }.toSet()
            require(set.size == members.length() && (creator != null || set.isNotEmpty()))
            tracks[id] = LocalTrackOrganization(creator, set)
        }
        return LocalTagSnapshot(tags = tags, tracks = tracks.toMap()).also {
            require(LocalUserTagEdits.isSupportedSnapshot(it))
        }
    }

    fun encode(snapshot: LocalTagSnapshot): String {
        require(LocalUserTagEdits.isSupportedSnapshot(snapshot))
        val tags = JSONArray()
        for (tag in snapshot.tags) tags.put(JSONObject().put("id", tag.id.value.toString()).put("name", tag.name))
        val tracks = JSONArray()
        for ((id, row) in snapshot.tracks.toList().sortedBy { it.first.value }) {
            require(row.creatorId != null || row.tagIds.isNotEmpty())
            val tagIds = JSONArray()
            row.tagIds.map { it.value.toString() }.sorted().forEach { tagIds.put(it) }
            tracks.put(
                JSONObject().put("id", id.value)
                    .put("creatorId", row.creatorId?.let { it.value.toString() } ?: JSONObject.NULL)
                    .put("tagIds", tagIds),
            )
        }
        return JSONObject().put("version", LOCAL_TAG_SCHEMA_VERSION).put("tags", tags).put("tracks", tracks)
            .toString().also(::checkSize)
    }

    private fun checkSize(raw: String) {
        require(raw.length <= MAX_ENCODED_TAGS_BYTES && raw.encodeToByteArray().size <= MAX_ENCODED_TAGS_BYTES)
    }
    private fun uuid(raw: String): UUID = UUID.fromString(raw).also { require(it.toString() == raw) }
    private fun JSONObject.expect(vararg fields: String) { require(keys().asSequence().toSet() == fields.toSet()) }
}

internal sealed interface UserTagStoreResult {
    data class Accepted(val snapshot: LocalTagSnapshot, val changed: Boolean) : UserTagStoreResult
    data class Rejected(val issue: LocalTagIssue) : UserTagStoreResult
    data object Unavailable : UserTagStoreResult
}

/** Single owner serializes calls. [commitEncoded] must be an atomic, durable write acknowledgement. */
internal class LocalUserTagStore(
    private val readEncoded: () -> String?,
    private val commitEncoded: (String) -> Boolean,
) {
    private var confirmed: LocalTagSnapshot? = null
    private var blocked = false

    fun load(): LocalTagSnapshot? {
        if (blocked) return null
        confirmed?.let { return it }
        return try {
            (readEncoded()?.let(LocalUserTagCodec::parse) ?: LocalTagSnapshot()).also { confirmed = it }
        } catch (_: Exception) {
            blocked = true
            null
        }
    }

    fun edit(retained: Set<LocalTrackId>, operation: LocalTagEdit): UserTagStoreResult {
        val before = load() ?: return UserTagStoreResult.Unavailable
        return when (val result = LocalUserTagEdits.apply(before, retained, operation)) {
            is LocalTagEditResult.Rejected -> UserTagStoreResult.Rejected(result.issue)
            is LocalTagEditResult.Accepted -> {
                if (!result.changed) return UserTagStoreResult.Accepted(before, false)
                val accepted = try {
                    commitEncoded(LocalUserTagCodec.encode(result.snapshot))
                } catch (_: Exception) { false }
                if (!accepted) {
                    blocked = true
                    UserTagStoreResult.Unavailable
                } else {
                    confirmed = result.snapshot
                    UserTagStoreResult.Accepted(result.snapshot, true)
                }
            }
        }
    }
}
