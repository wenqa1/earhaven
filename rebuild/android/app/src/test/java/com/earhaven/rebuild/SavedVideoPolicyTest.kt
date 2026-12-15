package com.earhaven.rebuild

import org.junit.Assert.*
import org.junit.Test

class SavedVideoPolicyTest {
    private val uri = "content://media/document/video%3A8"

    @Test fun capacityChecksPrecedeGrantsAndDoNotBlockReauthorization() {
        val video = LocalAudioSource.Direct(uri, VideoReadGrant.Adopted)
        assertEquals(VideoAdmission.Existing, SavedVideoPolicy.admission(uri, video, MAX_LOCAL_TRACKS))
        assertEquals(VideoAdmission.Full, SavedVideoPolicy.admission(uri, null, MAX_LOCAL_TRACKS))
        assertEquals(VideoAdmission.New, SavedVideoPolicy.admission(uri, null, MAX_LOCAL_TRACKS - 1))
        assertEquals(VideoAdmission.Conflict, SavedVideoPolicy.admission(uri, LocalAudioSource.Direct(uri), 1))
        for (bad in listOf("https://provider/file.mp4", "file:///movie.mp4", "content://provider/tree/root", "")) {
            assertEquals(VideoAdmission.Invalid, SavedVideoPolicy.admission(bad, null, 0))
        }
    }

    @Test fun neverTakeReadBeforeValidationOrWithoutReadAndPersistableAuthority() {
        var queries = 0
        var grants = 0
        fun tryRead(valid: Boolean, readable: Boolean, persistable: Boolean) =
            SavedVideoPolicy.retain(null, valid, readable, persistable, { queries++; false }, { grants++ })
        assertNull(tryRead(false, true, true))
        assertNull(tryRead(true, false, true))
        assertEquals(0, queries)
        assertNull(tryRead(true, true, false))
        assertEquals(1, queries)
        assertEquals(0, grants)
    }

    @Test fun exactExistingGrantIsAdoptedAndPriorOwnershipSurvivesReselection() {
        fun existing(previous: VideoReadGrant?) =
            SavedVideoPolicy.retain(previous, true, true, false, { true }, { fail("already held") })
        assertEquals(VideoReadGrant.Adopted, existing(null))
        assertEquals(VideoReadGrant.Adopted, existing(VideoReadGrant.Adopted))
        assertEquals(VideoReadGrant.Acquired, existing(VideoReadGrant.Acquired))
    }

    @Test fun newGrantMustBeConfirmedAndRevocationCanBeRepairedWithExplicitRead() {
        var exact = false
        var grants = 0
        assertEquals(VideoReadGrant.Acquired, SavedVideoPolicy.retain(
            VideoReadGrant.Adopted, true, true, true, { exact }, { exact = true; grants++ },
        ))
        assertEquals(1, grants)
        assertNull(SavedVideoPolicy.retain(null, true, true, true, { false }, {}))
        assertNull(SavedVideoPolicy.retain(null, true, true, true, { null }, { fail("unknown access") }))
        assertNull(SavedVideoPolicy.retain(null, true, true, true, { false }, { throw SecurityException() }))
    }

    @Test fun losingHeadphonesDuringPreparationCannotFallThroughToAnotherOutput() {
        assertTrue(SavedVideoPolicy.allowsFirstPlay(emptySet(), emptySet()))
        assertTrue(SavedVideoPolicy.allowsFirstPlay(setOf(8), setOf(8, 9)))
        assertFalse(SavedVideoPolicy.allowsFirstPlay(setOf(8), emptySet()))
        assertFalse(SavedVideoPolicy.allowsFirstPlay(setOf(8), setOf(9)))
        assertFalse(SavedVideoPolicy.allowsFirstPlay(setOf(8, 9), setOf(9)))
    }

    @Test fun requireRealAudioAndVideoMetadataAndHonorRotation() {
        fun ratio(type: String? = "video/mp4", degrees: Int = 0, duration: Long = 8000,
                  video: Boolean = true, audio: Boolean = true) =
            SavedVideoPolicy.displayAspect(type, 1920, 1080, degrees, duration, video, audio)
        assertEquals(16f / 9f, ratio()!!, .001f)
        assertEquals(9f / 16f, ratio(degrees = 270)!!, .001f)
        assertNull(ratio(degrees = 30))
        assertNull(ratio(type = "audio/mp4"))
        assertNull(ratio(type = "video/webm"))
        assertNull(ratio(video = false))
        assertNull(ratio(audio = false))
        assertNull(ratio(duration = 0))
        assertNull(ratio(duration = Long.MAX_VALUE))
    }

    @Test fun stalePictureCannotAttachToAnotherGenerationOrDetachItsReplacement() {
        val route = SavedPictureRoute<Any>(8L)
        val first = Any()
        val second = Any()
        assertFalse(route.attach(7L, first))
        assertTrue(route.attach(8L, first))
        assertFalse(route.attach(8L, first))
        assertTrue(route.attach(8L, second))
        assertFalse(route.detach(first))
        assertFalse(route.attach(9L, first))
        assertTrue(route.detach(second))
        assertFalse(route.detach(second))
    }
}
