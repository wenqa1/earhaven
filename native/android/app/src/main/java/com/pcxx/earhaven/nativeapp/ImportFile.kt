package com.pcxx.earhaven.nativeapp

import com.pcxx.earhaven.nativeapp.domain.ImportOutcome
import java.io.IOException

internal class ImportFileException(val outcome: ImportOutcome) : IOException()

internal fun importDisplayName(providedName: String?, ordinal: Int): String {
    val name = providedName?.trim()
    return name?.takeIf { candidate ->
        candidate.isNotEmpty() &&
            candidate.none { it == '/' || it == '\\' || it.isISOControl() } &&
            !(candidate.length >= 2 && candidate[0].isLetter() && candidate[1] == ':')
    } ?: "第 ${ordinal} 个文件"
}
