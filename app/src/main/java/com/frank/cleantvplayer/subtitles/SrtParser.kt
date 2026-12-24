package com.frank.cleantvplayer.subtitles

data class SrtCue(
    val index: String,
    val timestampLine: String,
    val text: String
)

object SrtParser {
    private val TIMESTAMP_REGEX = Regex(
        """^((?:\d{1,2}:)?\d{2}:\d{2}[,.]\d{3})\s*-->\s*((?:\d{1,2}:)?\d{2}:\d{2}[,.]\d{3})(?:\s+.*)?$"""
    )

    fun parse(rawContent: String): List<SrtCue> {
        val normalized = rawContent
            .removePrefix("\uFEFF")
            .replace("\r\n", "\n")
            .replace('\r', '\n')

        val blocks = normalized.split(Regex("""\n[ \t]*\n+"""))
        val cues = mutableListOf<SrtCue>()

        for (block in blocks) {
            val lines = block.lines().dropWhile { it.isBlank() }
            if (lines.isEmpty()) continue

            val firstTrimmed = lines.first().trim()
            if (firstTrimmed.startsWith("WEBVTT", ignoreCase = true) ||
                firstTrimmed.startsWith("NOTE", ignoreCase = true) ||
                firstTrimmed.startsWith("STYLE", ignoreCase = true) ||
                firstTrimmed.startsWith("REGION", ignoreCase = true)
            ) {
                continue
            }

            if (lines.size < 2) continue

            val timestampIdx = lines.indexOfFirst { TIMESTAMP_REGEX.matches(it.trim()) }
            if (timestampIdx < 0) continue

            val match = TIMESTAMP_REGEX.matchEntire(lines[timestampIdx].trim()) ?: continue
            val startNorm = normalizeSrtTimestamp(match.groupValues[1])
            val endNorm = normalizeSrtTimestamp(match.groupValues[2])
            val normalizedTimestampLine = "$startNorm --> $endNorm"

            val candidateIndex = if (timestampIdx > 0) lines[timestampIdx - 1].trim() else ""
            val isPositiveInt = candidateIndex.toIntOrNull()?.let { it > 0 } == true &&
                candidateIndex.all { it.isDigit() }
            val indexLine = if (isPositiveInt) candidateIndex else (cues.size + 1).toString()

            val textLines = lines.drop(timestampIdx + 1)
                .dropLastWhile { it.isBlank() }
            val text = textLines.joinToString("\n")

            cues.add(SrtCue(index = indexLine, timestampLine = normalizedTimestampLine, text = text))
        }
        return cues
    }

    private fun normalizeSrtTimestamp(raw: String): String {
        val commaFixed = raw.trim().replace('.', ',')
        val parts = commaFixed.split(':')
        return when (parts.size) {
            2 -> "00:${parts[0]}:${parts[1]}"
            3 -> "${parts[0].padStart(2, '0')}:${parts[1]}:${parts[2]}"
            else -> commaFixed
        }
    }

    fun format(cues: List<SrtCue>): String {
        return cues.joinToString("\n\n") { cue ->
            buildString {
                append(cue.index)
                append('\n')
                append(cue.timestampLine)
                if (cue.text.isNotEmpty()) {
                    append('\n')
                    append(cue.text)
                }
            }
        } + if (cues.isNotEmpty()) "\n" else ""
    }
}
