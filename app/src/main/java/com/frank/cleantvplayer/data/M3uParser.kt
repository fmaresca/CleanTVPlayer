package com.frank.cleantvplayer.data

import java.io.BufferedReader
import java.io.StringReader

object M3uParser {

    data class ParseResult(
        val totalFound: Int,
        val imported: List<ImportedChannel>,
        val skippedCount: Int,
        val skippedReasons: Map<String, Int>
    )

    private val ATTR_REGEX = Regex("""([a-zA-Z0-9_-]+)="([^"]*)"""")

    /**
     * Strips CR/LF and ASCII control characters and caps length to prevent header injection.
     */
    fun sanitizeHeaderValue(raw: String?, maxLen: Int = 512): String? {
        if (raw.isNullOrBlank()) return null
        val cleaned = buildString(raw.length.coerceAtMost(maxLen)) {
            for (ch in raw) {
                if (ch.code in 0x20..0x7E) {
                    append(ch)
                    if (length >= maxLen) break
                }
            }
        }.trim()
        return cleaned.ifBlank { null }
    }

    fun parse(content: String, sourceUrl: String? = null, requireHttps: Boolean = true): ParseResult {
        val reader = BufferedReader(StringReader(content))
        var line: String? = reader.readLine()

        val importedList = mutableListOf<ImportedChannel>()
        val seenUrls = mutableSetOf<String>()
        val skippedReasons = mutableMapOf<String, Int>()

        fun recordSkip(reason: String) {
            skippedReasons[reason] = (skippedReasons[reason] ?: 0) + 1
        }

        var totalFound = 0
        var currentTvgId: String? = null
        var currentTvgName: String? = null
        var currentLogo: String? = null
        var currentGroup: String? = null
        var currentUserAgent: String? = null
        var currentReferrer: String? = null
        var currentTitle: String? = null
        var hasExtInf = false

        while (line != null) {
            val trimmed = line.trim()
            if (trimmed.startsWith("#EXTINF:", ignoreCase = true)) {
                totalFound++
                hasExtInf = true
                currentTvgId = null
                currentTvgName = null
                currentLogo = null
                currentGroup = null
                currentUserAgent = null
                currentReferrer = null
                currentTitle = null

                // Extract attributes
                ATTR_REGEX.findAll(trimmed).forEach { match ->
                    val key = match.groupValues[1].lowercase()
                    val value = match.groupValues[2].trim()
                    when (key) {
                        "tvg-id" -> currentTvgId = value
                        "tvg-name" -> currentTvgName = value
                        "tvg-logo" -> currentLogo = value
                        "group-title" -> currentGroup = value
                        "http-user-agent" -> currentUserAgent = value
                        "http-referrer" -> currentReferrer = value
                    }
                }

                // Extract title after comma
                val commaIdx = trimmed.indexOf(',')
                if (commaIdx != -1 && commaIdx < trimmed.length - 1) {
                    currentTitle = trimmed.substring(commaIdx + 1).trim()
                }
            } else if (trimmed.startsWith("#EXTVLCOPT:", ignoreCase = true)) {
                val opt = trimmed.substring("#EXTVLCOPT:".length).trim()
                if (opt.startsWith("http-user-agent=", ignoreCase = true)) {
                    currentUserAgent = opt.substring("http-user-agent=".length).trim()
                } else if (opt.startsWith("http-referrer=", ignoreCase = true)) {
                    currentReferrer = opt.substring("http-referrer=".length).trim()
                }
            } else if (trimmed.startsWith("#EXTGRP:", ignoreCase = true)) {
                if (currentGroup.isNullOrBlank()) {
                    currentGroup = trimmed.substring("#EXTGRP:".length).trim()
                }
            } else if (!trimmed.startsWith("#") && trimmed.isNotBlank()) {
                // This is a stream URL candidate
                if (hasExtInf) {
                    hasExtInf = false
                    val streamUrl = trimmed

                    if (seenUrls.contains(streamUrl)) {
                        recordSkip("Duplicate stream URL")
                    } else if (requireHttps && streamUrl.startsWith("http://", ignoreCase = true)) {
                        recordSkip("Non-HTTPS (HTTP cleartext)")
                    } else if (!streamUrl.startsWith("http://", ignoreCase = true) && !streamUrl.startsWith("https://", ignoreCase = true)) {
                        recordSkip("Unsupported stream protocol")
                    } else {
                        seenUrls.add(streamUrl)
                        val channelName = currentTitle?.ifBlank { null }
                            ?: currentTvgName?.ifBlank { null }
                            ?: "Imported Channel ${importedList.size + 1}"
                        val group = currentGroup?.ifBlank { null } ?: "General"

                        importedList.add(
                            ImportedChannel(
                                id = ImportedChannel.generateId(streamUrl),
                                name = channelName,
                                streamUrl = streamUrl,
                                logoUrl = currentLogo?.ifBlank { null },
                                groupTitle = group,
                                userAgent = sanitizeHeaderValue(currentUserAgent),
                                httpReferrer = sanitizeHeaderValue(currentReferrer),
                                tvgId = currentTvgId?.ifBlank { null },
                                sourceUrl = sourceUrl,
                                importedAt = System.currentTimeMillis()
                            )
                        )
                    }
                }
            }
            line = reader.readLine()
        }

        val skippedCount = totalFound - importedList.size
        return ParseResult(
            totalFound = totalFound,
            imported = importedList,
            skippedCount = skippedCount,
            skippedReasons = skippedReasons
        )
    }
}
