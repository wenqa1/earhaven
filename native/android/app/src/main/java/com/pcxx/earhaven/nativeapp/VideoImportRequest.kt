package com.pcxx.earhaven.nativeapp

import android.net.Uri
import android.util.AtomicFile
import com.pcxx.earhaven.nativeapp.domain.ImportOutcome
import org.json.JSONObject
import java.io.File
import java.io.IOException

/** Private request information stays separate from the library records shown in the UI. */
internal data class VideoImportRequest(
    val source: Uri?,
    val ownsReadGrant: Boolean,
    val cover: VideoCoverSelection? = null,
    val trashOriginal: Boolean = false,
    val outcome: ImportOutcome? = null,
) {
    fun canRetry(files: VideoImportFiles): Boolean = outcome?.failed == true &&
        outcome != ImportOutcome.NoAudio && outcome != ImportOutcome.EmptyFile &&
        (cover != null || source != null || files.source.isFile)

    fun save(files: VideoImportFiles) {
        if (!files.directory.isDirectory && !files.directory.mkdirs()) throw IOException()
        val data = JSONObject()
            .put("source", source?.toString())
            .put("ownsReadGrant", ownsReadGrant)
            .put("trashOriginal", trashOriginal)
        when (val choice = cover) {
            VideoCoverSelection.Auto -> data.put("cover", "auto")
            VideoCoverSelection.Custom -> data.put("cover", "custom")
            is VideoCoverSelection.Frame -> data.put("cover", "frame").put("positionMs", choice.positionMs)
            null -> Unit
        }
        outcome?.let { data.put("outcome", it.name) }
        val record = AtomicFile(File(files.directory, "request.json"))
        val output = record.startWrite()
        try {
            output.write(data.toString().toByteArray(Charsets.UTF_8))
            record.finishWrite(output)
        } catch (failure: IOException) {
            record.failWrite(output)
            throw failure
        }
    }

    companion object {
        fun read(files: VideoImportFiles): VideoImportRequest? = runCatching {
            val record = AtomicFile(File(files.directory, "request.json"))
            val json = JSONObject(String(record.readFully(), Charsets.UTF_8))
            val uri = json.optString("source").takeIf(String::isNotEmpty)?.let(Uri::parse)
            require(uri == null || uri.scheme == "content")
            val cover = when (json.optString("cover")) {
                "auto" -> VideoCoverSelection.Auto
                "custom" -> VideoCoverSelection.Custom
                "frame" -> VideoCoverSelection.Frame(json.getLong("positionMs").also { require(it >= 0) })
                else -> null
            }
            val outcome = ImportOutcome.entries.firstOrNull { it.name == json.optString("outcome") }
            VideoImportRequest(uri, json.optBoolean("ownsReadGrant"), cover, json.optBoolean("trashOriginal"), outcome)
        }.getOrNull()
    }
}
