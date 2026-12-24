package com.frank.cleantvplayer.data

import com.frank.cleantvplayer.dvr.DvrScheduler
import java.text.Normalizer

/**
 * Shared case-insensitive, diacritic-insensitive, multi-token search matcher
 * across Live TV channels, Imported M3U channels, VOD MediaItems, DVR, and local lists.
 */
object SearchMatcher {

    private val DIACRITICS_REGEX = Regex("\\p{InCombiningDiacriticalMarks}+")

    private val MARKET_ALIASES: Map<String, List<String>> = mapOf(
        "new york" to listOf("new york", "ny", "nyc", "wabc", "wcbs", "wnbc", "wnyw", "wpix", "wwor", "wnju", "wxtv", "secaucus"),
        "los angeles" to listOf("los angeles", "la", "kabc", "kcbs", "knbc", "ktla", "kttv", "kcal", "kmex"),
        "chicago" to listOf("chicago", "wls", "wbbm", "wmaq", "wfld", "wgntv", "wgn"),
        "miami" to listOf("miami", "wplg", "wfor", "wtvj", "wsvn"),
        "dallas" to listOf("dallas", "wfaa", "ktvt", "kxas", "kdfw"),
        "houston" to listOf("houston", "ktrk", "khou", "kprc", "kriv"),
        "philadelphia" to listOf("philadelphia", "philly", "wpvi", "kyw", "wcau", "wtxf"),
        "boston" to listOf("boston", "wcvb", "wbz", "wbts", "wfxT", "whdh"),
        "san francisco" to listOf("san francisco", "sf", "kgo", "kpix", "kntv", "ktvu", "bay area"),
        "atlanta" to listOf("atlanta", "wsb", "wgcl", "wxia", "waga"),
        "washington" to listOf("washington", "dc", "wjla", "wusa", "wrc", "wttg")
    )

    fun normalize(input: String?): String {
        if (input.isNullOrBlank()) return ""
        val decomposed = Normalizer.normalize(input.trim(), Normalizer.Form.NFD)
        return DIACRITICS_REGEX.replace(decomposed, "").lowercase()
    }

    fun tokenize(normalizedQuery: String): List<String> {
        if (normalizedQuery.isBlank()) return emptyList()
        return normalizedQuery.split(Regex("\\s+")).filter { it.isNotBlank() }
    }

    fun matchesText(query: String, vararg fields: String?): Boolean {
        val normQuery = normalize(query)
        if (normQuery.isBlank()) return true
        val combined = fields.filterNotNull()
            .filter { it.isNotBlank() }
            .joinToString(" ") { normalize(it) }
        if (combined.isBlank()) return false
        if (combined.contains(normQuery)) return true
        val tokens = tokenize(normQuery)
        return tokens.isNotEmpty() && tokens.all { combined.contains(it) }
    }

    fun matchesChannel(
        channel: Channel,
        query: String,
        listPositionOneBased: Int? = null
    ): Boolean {
        val normQuery = normalize(query)
        if (normQuery.isBlank()) return true

        val currentProgTitle = channel.programs.firstOrNull()?.title
            ?.takeIf { it.isNotBlank() }
            ?: channel.schedules.firstOrNull()?.name
        val posStr = listPositionOneBased?.toString()

        // Numeric entry: match streamId or 1-based list position
        if (normQuery.all { it.isDigit() }) {
            val streamIdStr = channel.streamId.toString()
            if (streamIdStr == normQuery || streamIdStr.startsWith(normQuery)) return true
            if (posStr != null && (posStr == normQuery || posStr.startsWith(normQuery))) return true
        }

        val combined = listOfNotNull(
            channel.name,
            channel.channelId,
            channel.streamType,
            channel.tags,
            currentProgTitle,
            channel.streamId.takeIf { it > 0 }?.toString(),
            posStr
        ).joinToString(" ") { normalize(it) }

        if (combined.contains(normQuery)) return true

        val tokens = tokenize(normQuery)
        if (tokens.isNotEmpty() && tokens.all { combined.contains(it) }) return true

        // Check market/city aliases (e.g., "new york" -> NY/WABC/WCBS/etc.)
        val aliases = MARKET_ALIASES[normQuery]
        if (aliases != null && aliases.any { alias ->
                val normAlias = normalize(alias)
                // Word-boundary check for short 2-3 letter codes like "ny" / "la" / "sf"
                if (normAlias.length <= 3) {
                    Regex("\\b${Regex.escape(normAlias)}\\b").containsMatchIn(combined)
                } else {
                    combined.contains(normAlias)
                }
            }
        ) {
            return true
        }

        return false
    }

    fun channelMatchScore(channel: Channel, query: String, listPositionOneBased: Int? = null): Int {
        val normQuery = normalize(query)
        if (normQuery.isBlank()) return 0
        val normName = normalize(channel.name)
        val normChanId = normalize(channel.channelId)
        return when {
            normName == normQuery -> 100
            channel.streamId.toString() == normQuery -> 95
            listPositionOneBased?.toString() == normQuery -> 90
            normName.startsWith(normQuery) -> 80
            normName.contains(normQuery) -> 70
            normChanId.contains(normQuery) -> 60
            else -> 40
        }
    }

    fun matchesImportedChannel(
        channel: ImportedChannel,
        query: String,
        listPositionOneBased: Int? = null
    ): Boolean {
        val normQuery = normalize(query)
        if (normQuery.isBlank()) return true
        val posStr = listPositionOneBased?.toString()
        if (normQuery.all { it.isDigit() } && posStr != null && posStr.startsWith(normQuery)) {
            return true
        }
        return matchesText(
            normQuery,
            channel.name,
            channel.groupTitle,
            channel.tvgId,
            posStr
        )
    }

    fun matchesMediaItem(item: MediaItem, query: String): Boolean {
        val normQuery = normalize(query)
        if (normQuery.isBlank()) return true
        return matchesText(
            normQuery,
            item.title,
            item.episodeName,
            item.description,
            item.year,
            item.type
        )
    }

    fun matchesDvrRecording(rec: DvrRecording, query: String): Boolean {
        return matchesText(query, rec.title, rec.source)
    }

    fun matchesDvrRule(rule: DvrScheduler.SeriesPassRule, query: String): Boolean {
        return matchesText(query, rule.queryTitle, rule.channelName, rule.channelId)
    }

    fun matchesPlaybackPosition(pos: PlaybackPosition, query: String): Boolean {
        return matchesText(query, pos.title, pos.type)
    }

    fun extractQuickFilterChips(channels: List<Channel>): List<String> {
        val candidates = listOf("New York", "Los Angeles", "News", "Sports", "Local")
        if (channels.isEmpty()) return candidates
        return candidates.filter { chip ->
            channels.any { matchesChannel(it, chip) }
        }
    }
}
