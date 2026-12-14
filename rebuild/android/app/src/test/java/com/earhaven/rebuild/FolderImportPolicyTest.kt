package com.earhaven.rebuild

import org.junit.Assert.*
import org.junit.Test

class FolderImportPolicyTest {
    @Test fun verifiedAudioOrGenericKnownSuffixOnly() {
        assertTrue(isFolderAudio("audio/mpeg", "没有扩展名", false, false))
        assertTrue(isFolderAudio("APPLICATION/OCTET-STREAM", "合成.WAV", false, false))
        assertTrue(isFolderAudio(null, "夜.flac", false, false))
        assertFalse(isFolderAudio("image/png", "图片.mp3", false, false))
        assertFalse(isFolderAudio(null, "notes.txt", false, false))
        assertFalse(isFolderAudio("audio/", null, false, false))
    }

    @Test fun regularAndNonVirtualAreIndependentOfCosmeticName() {
        assertFalse(isFolderAudio("audio/mpeg", "audio.mp3", true, false))
        assertFalse(isFolderAudio("audio/mpeg", "audio.mp3", false, true))
        assertEquals("边界音频.wav", safeFolderLabel("　边界音频\u202e.wav　"))
        assertNull(safeFolderLabel(null))
        assertNull(safeFolderLabel("\u0000\u202A"))
        assertTrue(checkNotNull(safeFolderLabel("音".repeat(1000))).length <= 160)
    }

    @Test fun documentIdsAreBoundedOpaqueProviderKeys() {
        assertTrue(validOpaqueDocumentId("opaque:example/folder/one"))
        assertTrue(validOpaqueDocumentId("不同的文档 ID"))
        assertFalse(validOpaqueDocumentId(""))
        assertFalse(validOpaqueDocumentId("one\u0000two"))
        assertFalse(validOpaqueDocumentId("Z".repeat(1025)))
    }
}
