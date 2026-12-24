package com.frank.cleantvplayer.subtitles

import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

object SubtitleEncodingNormalizer {

    private fun resolveThaiLegacyCharset(): Charset {
        for (name in listOf("windows-874", "x-windows-874", "TIS-620")) {
            if (Charset.isSupported(name)) {
                return Charset.forName(name)
            }
        }
        return Charsets.ISO_8859_1
    }

    /**
     * Detects whether [bytes] are valid UTF-8 (stripping any UTF-8 BOM).
     */
    fun isValidUtf8(bytes: ByteArray): Boolean {
        val offset = if (hasUtf8Bom(bytes)) 3 else 0
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return try {
            decoder.decode(ByteBuffer.wrap(bytes, offset, bytes.size - offset))
            true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Detects legacy Windows-874 / TIS-620 Thai byte sequences when bytes are not valid UTF-8.
     */
    fun isLikelyTis620OrWindows874(bytes: ByteArray): Boolean {
        if (bytes.isEmpty() || isValidUtf8(bytes)) return false
        var thaiByteCount = 0
        for (byte in bytes) {
            val b = byte.toInt() and 0xFF
            if (b in 0xA1..0xDA || b in 0xDF..0xFB) {
                thaiByteCount++
            }
        }
        return thaiByteCount > 0
    }

    /**
     * Normalizes subtitle bytes to UTF-8 (without BOM).
     * Transcodes Windows-874 / TIS-620 byte sequences to UTF-8 so Thai vowels and tone marks
     * render cleanly without broken glyphs.
     */
    fun normalizeToUtf8Bytes(bytes: ByteArray): ByteArray {
        if (bytes.isEmpty()) return bytes
        if (hasUtf8Bom(bytes) && isValidUtf8(bytes)) {
            return bytes.copyOfRange(3, bytes.size)
        }
        if (isValidUtf8(bytes)) {
            return bytes
        }
        val legacyCharset = if (isLikelyTis620OrWindows874(bytes)) {
            resolveThaiLegacyCharset()
        } else {
            Charsets.ISO_8859_1
        }
        val decoded = String(bytes, legacyCharset)
        return decoded.toByteArray(Charsets.UTF_8)
    }

    fun normalizeToUtf8String(bytes: ByteArray): String {
        return String(normalizeToUtf8Bytes(bytes), Charsets.UTF_8)
    }

    /**
     * Normalizes [file] to UTF-8. Writes a `utf8_` sibling file into [outputDir] (or `file.parentFile`
     * when [outputDir] is null) if transcoding was needed, or returns [file] if already clean UTF-8 without BOM.
     */
    fun ensureThaiUtf8File(file: File, outputDir: File? = null): File {
        return try {
            val rawBytes = file.readBytes()
            val normalized = normalizeToUtf8Bytes(rawBytes)
            if (normalized.contentEquals(rawBytes)) {
                file
            } else {
                val targetDir = (outputDir ?: file.parentFile)?.apply { if (!exists()) mkdirs() }
                val targetName = if (file.name.startsWith("utf8_")) file.name else "utf8_${file.name}"
                val targetFile = File(targetDir, targetName)
                targetFile.writeBytes(normalized)
                targetFile
            }
        } catch (_: Exception) {
            file
        }
    }

    private fun hasUtf8Bom(bytes: ByteArray): Boolean {
        return bytes.size >= 3 &&
            (bytes[0].toInt() and 0xFF) == 0xEF &&
            (bytes[1].toInt() and 0xFF) == 0xBB &&
            (bytes[2].toInt() and 0xFF) == 0xBF
    }
}
