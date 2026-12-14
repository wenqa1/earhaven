package com.earhaven.rebuild

import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class PortablePreviewDecoderTest {
    private val digest = "f8bd8d89a7118e1dd6106af812d39c75d77b38d64ac947687f765e880d7b9a65"
    private val local = PortableFingerprintRow(UUID(0, 1), PortableFingerprint(digest, 88_244))
    private val a = "pending-local:00000000-0000-4000-8000-000000000001"
    private val b = "pending-local:00000000-0000-4000-8000-000000000002"
    private val media = """{"title":"短雨","artist":"合成","album":null,"durationMs":2000,"sourceTrackKey":null,"contentSha256":"$digest","contentSizeBytes":88244}"""
    private val secret = "SYNTHETIC_DROP_ME"
    private fun full(
        field: String = "",
        type: String = "earhaven-backup",
        version: String = "11",
        lists: String = "[]",
    ) = """{"type":"$type","schemaVersion":$version,"createdAt":0,"appVersion":"fixture","prefs":{"strings":{"unused":"$secret"},"floats":{"unused":-1.25e-3}},"playlists":$lists$field}"""

    private fun library(body: String) = ""","localOffline":{"library":{$body},"creatorCovers":{"ignore":"$secret"}}"""
    private fun mirror(trackList: String, type: String = "earhaven-playlists") =
        """{"type":"$type","schemaVersion":4,"updatedAtMillis":0,"installSignature":"$secret","playlists":$trackList}"""

    private fun playlist(payload: String, mode: String = "custom", id: Long = 42) =
        """{"id":$id,"title":"旧歌单","subtitle":"","mode":"$mode","createdAtMillis":0,"customCoverUri":"file:///fixture-only/$secret",$payload}"""

    private fun decode(source: String) = PortablePreviewDecoder.decode(source.encodeToByteArray())
    private fun ready(source: String) = (decode(source) as PortablePreviewResult.Ready).preview
    private fun malformed(source: String) = assertEquals(PortablePreviewResult.Rejected.MALFORMED, decode(source))
    private fun limited(source: String) = assertEquals(PortablePreviewResult.Rejected.LIMIT, decode(source))

    @Test fun knownEnvelopesOnlyAndNoTypeOrVersionGuessing() {
        assertEquals(PortableMatchFormat.FULL_V10, ready(full(type = "lastwave-backup", version = "10")).format)
        for (type in listOf("lastwave-backup", "earhaven-backup")) {
            assertEquals(PortableMatchFormat.FULL_V11, ready(full(type = type)).format)
        }
        for (type in listOf("lastwave-playlists", "earhaven-playlists")) {
            assertEquals(PortableMatchFormat.PLAYLIST_MIRROR_V4, ready(mirror("[]", type)).format)
        }
        for (unsupported in listOf(
            full(type = "other"), full(version = "10"), full(version = "-1"), full(version = "12"),
            mirror("[]").replace(":4,", ":3,"), mirror("[]").replace(":4,", ":5,"),
        )) assertEquals(PortablePreviewResult.Rejected.UNSUPPORTED, decode(unsupported))
        malformed(full().replace(""""type":"earhaven-backup",""", ""))
        malformed(full().replace(""""schemaVersion":11,""", ""))
        malformed(full(version = """"11""""))
        malformed(full(version = "11.0"))
        malformed(full(""","updatedAtMillis":0"""))
        malformed(full(""","unknownSection":{}"""))
        malformed(mirror("[]").replace(""""playlists":[]""", """"playlists":[],"localOffline":{}"""))
    }

    @Test fun absentOrNullIsNotAnEmptyDestination() {
        for (field in listOf("", ""","localOffline":null""", ""","localOffline":{}""", ""","localOffline":{"library":null}""")) {
            assertNull(ready(full(field)).offline)
        }
        assertNull(ready(mirror("[]")).offline)
        val omitted = checkNotNull(ready(full(library(""))).offline)
        assertNull(omitted.catalog)
        assertNull(omitted.playlists)
        assertNull(omitted.favorites)
        assertNull(omitted.categories)
        val empty = checkNotNull(ready(full(library(
            """"pendingMedia":{},"likedUrls":[],"playlists":[],"categories":{"groups":[],"tracks":{}}""",
        ))).offline)
        assertTrue(checkNotNull(empty.catalog).isEmpty())
        assertTrue(checkNotNull(empty.playlists).isEmpty())
        assertTrue(checkNotNull(empty.favorites).isEmpty())
        assertTrue(checkNotNull(empty.categories?.groups).isEmpty())
        assertTrue(checkNotNull(empty.categories.assignments).isEmpty())
        malformed(full(""","localOffline":{"library":false}"""))
    }

    @Test fun localReferencesAreOpaqueOrderedAndJoinOnlyBySourceRecord() {
        val body = """
            "pendingMedia":{"$a":$media},
            "likedUrls":["$a","$a"],
            "playlists":[{"id":"one","name":"夜航","trackUrls":["$b","$a","$b"]},{"id":"two","name":"海","trackUrls":["$a"]}],
            "categories":{"groups":[{"id":"g","kind":"TAG","name":"雨声"},{"id":"c","kind":"CREATOR","name":"作曲"}],
             "tracks":{"$a":{"creatorId":"c","tagIds":["g","g","absent"]}}}
        """.trimIndent()
        val source = full(library(body))
        val preview = ready(source)
        val offline = checkNotNull(preview.offline)
        val id = checkNotNull(offline.catalog).single()
        val order = checkNotNull(offline.playlists)
        assertEquals(listOf(id), offline.favorites)
        assertEquals(2, order[0]?.size)
        assertEquals(id, order[0]?.last())
        assertEquals(listOf(id), order[1])
        val membership = checkNotNull(offline.categories?.assignments).single()
        assertEquals(id, membership.track)
        assertEquals(1, membership.creatorIndex)
        assertEquals(listOf(0), membership.tagIndices)
        assertEquals(1, membership.unknownGroups)
        val matches = preview.matches(listOf(local))
        assertEquals(PortableTrackMatch.Matched(local.id), matches[id])
        assertEquals(PortableTrackMatch.UnknownReference, matches[checkNotNull(order[0]).first()])
        assertNotEquals(id, ready(source).offline?.catalog?.single())
    }

    @Test fun oldAbsentAndAmbiguousFingerprintsNeverGuess() {
        val original = """{"title":"短雨","artist":"合成","album":null,"durationMs":2000,"ambiguousInBackup":false}"""
        val records = library(""""pendingMedia":{"$a":$media}""")
        for (preview in listOf(
            ready(full(records.replace(media, original), "lastwave-backup", "10")),
            ready(full(records, "lastwave-backup", "10")),
            ready(full(records.replace(media, original))),
        )) {
            val id = checkNotNull(preview.offline?.catalog).single()
            assertEquals(PortableTrackMatch.Unverified, preview.matches(listOf(local))[id])
        }
        val duplicate = ready(full(library(""""pendingMedia":{"$a":$media,"$b":$media}""")))
        val results = duplicate.matches(listOf(local))
        for (id in checkNotNull(duplicate.offline?.catalog)) assertEquals(PortableTrackMatch.Ambiguous, results[id])
        malformed(full(records.replace(digest, digest.uppercase())))
        malformed(full(records.replace("88244", "0")))
        malformed(full(records.replace(a, "content://fixtures.invalid/doc")))
    }

    @Test fun mirrorNeverReplaysAddressesOrTrustsFingerprintAndRetainsOrder() {
        val first = """{"name":"同名","url":"content://fixtures.invalid/$secret","image":"https://fixtures.invalid/$secret","contentSha256":"$digest"}"""
        val second = first.replace("invalid/", "invalid/other/")
        val custom = playlist(""""tracks":[$first,$second,$first,{"url":null},{}]""")
        val builtin = playlist(""""tracks":[]""", mode = "local", id = 43)
        val result = ready(mirror("[$custom,$builtin]", "lastwave-playlists"))
        assertEquals(1, result.skippedPlaylists)
        val order = result.customPlaylists.single()
        assertEquals(4, order.size)
        assertEquals(order.distinct(), order)
        val matches = result.matches(listOf(local))
        assertTrue(order.all { matches[it] == PortableTrackMatch.Unverified })
        val summary = "$result $order $matches"
        for (value in listOf(secret, "://", digest, "同名", "旧歌单")) assertFalse(summary.contains(value))
    }

    @Test fun nestedPayloadHasOwnGrammarAndCannotBorrowCatalogIdentity() {
        val field = library(""""pendingMedia":{"$a":$media}""")
        val custom = playlist(""""tracksJson":"[{\"url\":\"$a\"}]"""")
        val result = ready(full(field, lists = "[$custom]"))
        val id = result.customPlaylists.single().single()
        val matches = result.matches(listOf(local))
        assertEquals(PortableTrackMatch.Unverified, matches[id])
        assertEquals(PortableTrackMatch.Matched(local.id), matches[checkNotNull(result.offline?.catalog).single()])
        malformed(full(lists = "[$custom,$custom]"))
        malformed(full(lists = "[${playlist(""""tracksJson":"[{\"url\":null,\"url\":\"a\"}]"""")}]"))
        malformed(full(lists = "[${playlist(""""tracksJson":"[}"""")}]"))
        malformed(mirror("[$custom]"))
        malformed(mirror("[${playlist(""""tracks":[null]""", "local")}]"))
    }

    @Test fun malformedAndTruncatedDataNeverYieldPartialPreviews() {
        val text = full(library(""""likedUrls":["$a"]"""))
        for (end in text.indices) malformed(text.take(end))
        malformed(text + "{}")
        malformed(full(""","pre\u0066s":{}"""))
        malformed(full(library(""""likedUrls":null,"likedUrls":[]""")))
        malformed(full(library(""""playlists":[{"id":"a","name":"n"},{"id":"a","name":"m"}]""")))
        malformed(full(library(""""categories":{"groups":[{"id":"g","kind":"TAG","name":"x"}],"tracks":{"$a":{"creatorId":"g"}}}""")))
        for (invalid in listOf("01", "1e", "[1,]", "{x:2}", "/*comment*/0", """"\ud800"""", """"\uDC00"""", """"\x01"""")) {
            malformed(full().replace("-1.25e-3", invalid))
        }
        assertEquals(PortablePreviewResult.Rejected.MALFORMED, PortablePreviewDecoder.decode(byteArrayOf(0xc0.toByte(), 0x80.toByte())))
        ready(full().replace(secret, """笑\ud83d\ude0a"""))
    }

    @Test fun byteDepthTextCountAndAggregateBudgetsAreAppliedBeforeProjection() {
        assertEquals(PortablePreviewResult.Rejected.LIMIT, PortablePreviewDecoder.decode(ByteArray(PortablePreviewDecoder.MAX_BYTES + 1)))
        val deep = "[".repeat(17) + "]".repeat(17)
        limited(full().replace("-1.25e-3", deep))
        limited(full(lists = "[${playlist(""""tracksJson":"$deep"""")}]"))
        limited(full().replace(secret, "a".repeat(256 * 1024 + 1)))
        limited(full(lists = List(257) { "{}" }.joinToString(",", "[", "]")))
        limited(full(library(""""likedUrls":[${"0,".repeat(8192)}0]""")))
        val many = "[" + "{},".repeat(7999) + "{}]"
        limited(full(lists = (1L..13L).joinToString(",", "[", "]") { playlist(""""tracksJson":"$many"""", "local", it) }))
    }
}
