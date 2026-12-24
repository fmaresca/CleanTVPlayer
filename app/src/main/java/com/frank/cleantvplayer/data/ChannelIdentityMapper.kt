package com.frank.cleantvplayer.data

import android.content.Context
import com.frank.cleantvplayer.util.AtomicFileHelper
import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import java.io.File
import java.text.Normalizer
import java.util.concurrent.ConcurrentHashMap

/**
 * Stage 3 (v1.50.1-vc112): Channel-identity normalization & persistent mapping layer.
 * - Strips quality/resolution tokens, country tags, and +1/+2 timeshift suffixes.
 * - Applies Thai Unicode NFC normalization.
 * - Persists manual maps, never-match overrides, aliases, and confidence across refreshes.
 * - Leaves below-threshold matches blank (never guesses).
 */
object ChannelIdentityMapper {
    const val MIN_CONFIDENCE = 0.80
    private const val MAP_FILE_NAME = "channel_identity_map.json"

    private val BRACKET_COUNTRY_RE = Regex("\\[\\s*(?:TH|US|UK|EN|GB|CA|AU|INT|ASIA)\\s*]|\\(\\s*(?:TH|US|UK|EN|GB|CA|AU|INT|ASIA)\\s*\\)", RegexOption.IGNORE_CASE)
    private val QUALITY_TOKEN_RE = Regex("\\b(?:UHD|FHD|HD|SD|4K|8K|1080P|1080I|720P|576P|480P|HEVC|H265|H264|RAW|BACKUP|ALT|VIP)\\b", RegexOption.IGNORE_CASE)
    private val COUNTRY_PREFIX_RE = Regex("^(?:TH|US|UK|GB|CA|AU|EN)\\s*[:|\\-/]+\\s*", RegexOption.IGNORE_CASE)
    private val COUNTRY_SUFFIX_RE = Regex("\\s*[:|\\-/]+\\s*(?:TH|US|UK|GB|CA|AU|EN)$", RegexOption.IGNORE_CASE)
    private val TIMESHIFT_RE = Regex("\\s*\\+\\s*[123]\\b")
    private val PUNCT_RE = Regex("[^\\p{L}\\p{M}\\p{N}\\s]")
    private val MULTI_SPACE_RE = Regex("\\s+")

    data class IdentityRecord(
        @SerializedName("providerKey") val providerKey: String,
        @SerializedName("canonicalId") val canonicalId: String? = null,
        @SerializedName("alias") val alias: String = "",
        @SerializedName("confidence") val confidence: Double = 0.0,
        @SerializedName("source") val source: String = "none",
        @SerializedName("manualOverride") val manualOverride: Boolean = false,
        @SerializedName("neverMatch") val neverMatch: Boolean = false,
        @SerializedName("updatedAtMs") val updatedAtMs: Long = System.currentTimeMillis()
    )

    data class MatchCandidate(
        val id: String,
        val name: String,
        val country: String = ""
    )

    data class MatchResult(
        val canonicalId: String,
        val confidence: Double,
        val matchedName: String
    )

    private val records = ConcurrentHashMap<String, IdentityRecord>()
    private val gson = Gson()
    private val persistExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val MAX_RECORDS = 1000
    @Volatile private var loaded = false

    fun normalizeName(raw: String): String {
        if (raw.isBlank()) return ""
        var s = Normalizer.normalize(raw.trim(), Normalizer.Form.NFC)
        s = s.substringAfter('|').let { after ->
            if (raw.contains('|') && raw.substringBefore('|').trim().length <= 4) after else s
        }
        s = BRACKET_COUNTRY_RE.replace(s, " ")
        s = COUNTRY_PREFIX_RE.replace(s, " ")
        s = COUNTRY_SUFFIX_RE.replace(s, " ")
        s = TIMESHIFT_RE.replace(s, " ")
        s = QUALITY_TOKEN_RE.replace(s, " ")
        s = PUNCT_RE.replace(s, " ")
        s = MULTI_SPACE_RE.replace(s, " ").trim().lowercase()
        return s
    }

    fun matchChannel(rawName: String, candidates: List<MatchCandidate>): MatchResult? {
        val norm = normalizeName(rawName)
        if (norm.isBlank() || candidates.isEmpty()) return null
        val queryTokens = norm.split(' ').filter { it.isNotBlank() }.toSet()
        if (queryTokens.isEmpty()) return null

        var best: MatchResult? = null
        for (cand in candidates) {
            val candNorm = normalizeName(cand.name)
            if (candNorm.isBlank()) continue
            if (candNorm == norm) {
                return MatchResult(canonicalId = cand.id, confidence = 1.0, matchedName = cand.name)
            }
            val candTokens = candNorm.split(' ').filter { it.isNotBlank() }.toSet()
            if (candTokens.isEmpty()) continue
            val inter = queryTokens.intersect(candTokens).size.toDouble()
            val union = queryTokens.union(candTokens).size.toDouble()
            val jaccard = if (union > 0.0) inter / union else 0.0
            if (jaccard >= MIN_CONFIDENCE && (best == null || jaccard > best.confidence)) {
                best = MatchResult(canonicalId = cand.id, confidence = jaccard, matchedName = cand.name)
            }
        }
        return best
    }

    fun ensureLoaded(context: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            val file = File(context.applicationContext.filesDir, MAP_FILE_NAME)
            val result = AtomicFileHelper.readJsonListWithRecovery(file, gson, IdentityRecord::class.java)
            if (!result.quarantined) {
                records.clear()
                result.items.forEach { rec ->
                    if (rec.providerKey.isNotBlank()) records[rec.providerKey] = rec
                }
            }
            loaded = true
        }
    }

    private fun persistAsync(context: Context) {
        val appCtx = context.applicationContext
        persistExecutor.execute {
            runCatching {
                if (records.size > MAX_RECORDS) {
                    val pinned = records.values.filter { it.manualOverride || it.neverMatch }
                    val autoKeep = records.values
                        .filter { !it.manualOverride && !it.neverMatch }
                        .sortedByDescending { it.updatedAtMs }
                        .take((MAX_RECORDS - pinned.size).coerceAtLeast(0))
                    val keepKeys = (pinned + autoKeep).map { it.providerKey }.toSet()
                    records.keys.retainAll(keepKeys)
                }
                val file = File(appCtx.filesDir, MAP_FILE_NAME)
                AtomicFileHelper.writeTextAtomic(file, gson.toJson(records.values.toList()))
            }
        }
    }

    fun getRecordIfLoaded(providerName: String): IdentityRecord? {
        if (!loaded) return null
        return records[normalizeName(providerName)]
    }

    fun getRecord(context: Context, providerName: String): IdentityRecord? {
        ensureLoaded(context)
        return records[normalizeName(providerName)]
    }

    fun setManualMapping(context: Context, providerName: String, canonicalId: String, alias: String = providerName) {
        ensureLoaded(context)
        val key = normalizeName(providerName)
        if (key.isBlank()) return
        records[key] = IdentityRecord(
            providerKey = key,
            canonicalId = canonicalId,
            alias = alias,
            confidence = 1.0,
            source = "manual",
            manualOverride = true,
            neverMatch = false,
            updatedAtMs = System.currentTimeMillis()
        )
        IptvOrgMetadataEnricher.invalidateMemo()
        persistAsync(context)
    }

    fun markNeverMatch(context: Context, providerName: String) {
        ensureLoaded(context)
        val key = normalizeName(providerName)
        if (key.isBlank()) return
        records[key] = IdentityRecord(
            providerKey = key,
            canonicalId = null,
            alias = providerName,
            confidence = 0.0,
            source = "never_match",
            manualOverride = true,
            neverMatch = true,
            updatedAtMs = System.currentTimeMillis()
        )
        IptvOrgMetadataEnricher.invalidateMemo()
        persistAsync(context)
    }

    fun clearOverride(context: Context, providerName: String) {
        ensureLoaded(context)
        val key = normalizeName(providerName)
        if (key.isBlank()) return
        records.remove(key)
        IptvOrgMetadataEnricher.invalidateMemo()
        persistAsync(context)
    }

    fun saveAutoMatch(context: Context, providerName: String, match: MatchResult, source: String) {
        val key = normalizeName(providerName)
        if (key.isBlank()) return
        val existing = records[key]
        if (existing != null && (existing.manualOverride || existing.neverMatch)) return
        records[key] = IdentityRecord(
            providerKey = key,
            canonicalId = match.canonicalId,
            alias = match.matchedName,
            confidence = match.confidence,
            source = source,
            manualOverride = false,
            neverMatch = false,
            updatedAtMs = System.currentTimeMillis()
        )
        persistAsync(context)
    }

    fun diagnosticsSummary(context: Context): String {
        ensureLoaded(context)
        val total = records.size
        val manual = records.values.count { it.manualOverride && !it.neverMatch }
        val never = records.values.count { it.neverMatch }
        val auto = records.values.count { !it.manualOverride && !it.neverMatch && it.canonicalId != null }
        return "identityMap(total=$total auto=$auto manual=$manual never=$never)"
    }
}
