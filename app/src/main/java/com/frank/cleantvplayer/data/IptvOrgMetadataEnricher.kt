package com.frank.cleantvplayer.data

import android.content.Context
import com.frank.cleantvplayer.util.AtomicFileHelper
import com.google.gson.Gson
import com.google.gson.JsonParser
import com.google.gson.annotations.SerializedName
import okhttp3.Request
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Stage 3/vc115: Weekly offline-cached iptv-org/database metadata subset (Unlicense/CC0).
 * - Metadata ONLY (channels.json + logos.json) filtered to TH & US; ZERO playlists fetched/used.
 * - Gap-fill ONLY: provider logo ALWAYS wins.
 * - Non-blocking on UI threads: returns null immediately if cache has not yet been preloaded on IO.
 */
object IptvOrgMetadataEnricher {
    const val CHANNELS_API_URL = "https://iptv-org.github.io/api/channels.json"
    const val LOGOS_API_URL = "https://iptv-org.github.io/api/logos.json"
    val ALLOWED_COUNTRIES = setOf("TH", "US")
    const val CACHE_TTL_MS = 7L * 24L * 60L * 60L * 1000L
    const val MAX_CACHE_ENTRIES = 3000
    const val ATTRIBUTION_NOTICE =
        "Channel metadata & fallback logos: iptv-org/database (Unlicense/CC0). All channel trademarks belong to their respective owners."

    private const val CACHE_FILE_NAME = "iptv_org_metadata_cache.json"
    private const val MISS_SENTINEL = ""

    data class MetaEntry(
        @SerializedName("id") val id: String,
        @SerializedName("name") val name: String,
        @SerializedName("country") val country: String,
        @SerializedName("logoUrl") val logoUrl: String? = null
    )

    private data class CachePayload(
        @SerializedName("savedAtMs") val savedAtMs: Long = 0L,
        @SerializedName("entries") val entries: List<MetaEntry> = emptyList()
    )

    private val gson = Gson()
    private val refreshInFlight = AtomicBoolean(false)
    @Volatile private var cachedEntries: List<MetaEntry> = emptyList()
    @Volatile private var logoByIdMap: Map<String, String> = emptyMap()
    @Volatile private var logoByNormalizedName: Map<String, String> = emptyMap()
    @Volatile private var candidateIndex: List<ChannelIdentityMapper.MatchCandidate> = emptyList()
    private val logoMemo = ConcurrentHashMap<String, String>()
    private val pendingLookups = ConcurrentHashMap.newKeySet<String>()
    private val matchScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO
    )
    @Volatile private var cachedAtMs: Long = 0L
    @Volatile private var loaded = false

    private fun rebuildIndex(entries: List<MetaEntry>) {
        cachedEntries = entries
        logoByIdMap = entries.mapNotNull { e -> e.logoUrl?.let { e.id to it } }.toMap()
        val normMap = HashMap<String, String>(entries.size)
        for (e in entries) {
            val url = e.logoUrl ?: continue
            val norm = ChannelIdentityMapper.normalizeName(e.name)
            if (norm.isNotBlank() && !normMap.containsKey(norm)) {
                normMap[norm] = url
            }
        }
        logoByNormalizedName = normMap
        candidateIndex = entries.map { ChannelIdentityMapper.MatchCandidate(it.id, it.name, it.country) }
        logoMemo.clear()
        pendingLookups.clear()
    }

    fun ensureLoaded(context: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            val file = File(context.applicationContext.filesDir, CACHE_FILE_NAME)
            if (file.exists()) {
                runCatching {
                    val payload = gson.fromJson(file.readText(Charsets.UTF_8), CachePayload::class.java)
                    if (payload != null) {
                        cachedAtMs = payload.savedAtMs
                        rebuildIndex(payload.entries.take(MAX_CACHE_ENTRIES))
                    }
                }
            }
            loaded = true
        }
    }

    fun isCacheFresh(nowMs: Long = System.currentTimeMillis()): Boolean {
        return cachedAtMs > 0L && cachedEntries.isNotEmpty() && (nowMs - cachedAtMs) < CACHE_TTL_MS
    }

    /**
     * Strictly non-blocking in-memory fallback logo lookup.
     * Provider logo ALWAYS wins. Returns null immediately if cache is not yet preloaded on IO.
     */
    fun resolveFallbackLogo(context: Context, channelName: String, providerLogoUrl: String?): String? {
        if (!providerLogoUrl.isNullOrBlank()) return providerLogoUrl
        if (!com.frank.cleantvplayer.util.FallbackPreferences.isThirdPartyMetadataEnabled(context)) return null
        if (!loaded || candidateIndex.isEmpty()) return null
        val normKey = ChannelIdentityMapper.normalizeName(channelName)
        if (normKey.isBlank()) return null

        logoMemo[normKey]?.let { memo ->
            return memo.takeIf { it.isNotEmpty() }
        }
        val rec = ChannelIdentityMapper.getRecordIfLoaded(channelName)
        if (rec?.neverMatch == true) {
            logoMemo[normKey] = MISS_SENTINEL
            return null
        }
        if (rec?.canonicalId != null) {
            val mapped = logoByIdMap[rec.canonicalId]
            logoMemo[normKey] = mapped ?: MISS_SENTINEL
            return mapped
        }
        // O(1) pre-indexed exact normalized name lookup (strictly off-UI-thread for fuzzy matching).
        logoByNormalizedName[normKey]?.let { exact ->
            logoMemo[normKey] = exact
            return exact
        }
        // Schedule O(N) fuzzy match asynchronously on Dispatchers.IO so UI thread never blocks.
        if (pendingLookups.add(normKey)) {
            val appCtx = context.applicationContext
            matchScope.launch {
                try {
                    val match = ChannelIdentityMapper.matchChannel(channelName, candidateIndex)
                    if (match == null) {
                        logoMemo[normKey] = MISS_SENTINEL
                    } else {
                        ChannelIdentityMapper.saveAutoMatch(appCtx, channelName, match, "iptv-org")
                        logoMemo[normKey] = logoByIdMap[match.canonicalId] ?: MISS_SENTINEL
                    }
                } finally {
                    pendingLookups.remove(normKey)
                }
            }
        }
        return null
    }

    fun invalidateMemo() {
        logoMemo.clear()
    }

    fun getCandidateEntries(): List<ChannelIdentityMapper.MatchCandidate> = candidateIndex

    fun searchCandidates(query: String, limit: Int = 30): List<ChannelIdentityMapper.MatchCandidate> {
        val q = ChannelIdentityMapper.normalizeName(query)
        val pool = candidateIndex
        if (pool.isEmpty()) return emptyList()
        if (q.isBlank()) return pool.take(limit)
        return pool.filter { cand ->
            cand.name.contains(query.trim(), ignoreCase = true) ||
                ChannelIdentityMapper.normalizeName(cand.name).contains(q) ||
                cand.id.contains(query.trim(), ignoreCase = true)
        }.sortedWith(
            compareByDescending<ChannelIdentityMapper.MatchCandidate> { it.country.equals("TH", ignoreCase = true) }
                .thenByDescending { it.country.equals("US", ignoreCase = true) }
                .thenBy { it.name.lowercase() }
        ).take(limit)
    }

    fun refreshIfStale(context: Context) {
        if (!com.frank.cleantvplayer.util.FallbackPreferences.isThirdPartyMetadataEnabled(context)) return
        ChannelIdentityMapper.ensureLoaded(context)
        ensureLoaded(context)
        if (isCacheFresh() || !refreshInFlight.compareAndSet(false, true)) return
        try {
            val client = MediaApiClient.getInstance(context).streamingOkHttpClient.newBuilder()
                .cache(null)
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(10, TimeUnit.SECONDS)
                .build()
            // Stream-parse channels.json first and collect ONLY TH/US entries (low peak RAM).
            val wantedChannels = ArrayList<MetaEntry>()
            val wantedIds = HashSet<String>()
            client.newCall(Request.Builder().url(CHANNELS_API_URL).build()).execute().use { r ->
                if (!r.isSuccessful) return
                val body = r.body ?: return
                com.google.gson.stream.JsonReader(body.charStream()).use { reader ->
                    reader.beginArray()
                    while (reader.hasNext() && wantedChannels.size < MAX_CACHE_ENTRIES) {
                        var id: String? = null
                        var name: String? = null
                        var country: String? = null
                        reader.beginObject()
                        while (reader.hasNext()) {
                            when (reader.nextName()) {
                                "id" -> id = if (reader.peek() == com.google.gson.stream.JsonToken.STRING) reader.nextString() else { reader.skipValue(); null }
                                "name" -> name = if (reader.peek() == com.google.gson.stream.JsonToken.STRING) reader.nextString() else { reader.skipValue(); null }
                                "country" -> country = if (reader.peek() == com.google.gson.stream.JsonToken.STRING) reader.nextString().uppercase() else { reader.skipValue(); null }
                                else -> reader.skipValue()
                            }
                        }
                        reader.endObject()
                        if (country != null && country in ALLOWED_COUNTRIES && !id.isNullOrBlank() && !name.isNullOrBlank()) {
                            wantedChannels.add(MetaEntry(id = id, name = name, country = country, logoUrl = null))
                            wantedIds.add(id)
                        }
                    }
                    reader.endArray()
                }
            }
            if (wantedIds.isEmpty()) return

            // Stream-parse logos.json and retain ONLY logos belonging to our filtered TH/US ids.
            val logoById = HashMap<String, String>()
            client.newCall(Request.Builder().url(LOGOS_API_URL).build()).execute().use { r ->
                if (!r.isSuccessful) return
                val body = r.body ?: return
                com.google.gson.stream.JsonReader(body.charStream()).use { reader ->
                    reader.beginArray()
                    while (reader.hasNext()) {
                        var channelId: String? = null
                        var url: String? = null
                        reader.beginObject()
                        while (reader.hasNext()) {
                            when (reader.nextName()) {
                                "channel" -> channelId = if (reader.peek() == com.google.gson.stream.JsonToken.STRING) reader.nextString() else { reader.skipValue(); null }
                                "url" -> url = if (reader.peek() == com.google.gson.stream.JsonToken.STRING) reader.nextString() else { reader.skipValue(); null }
                                else -> reader.skipValue()
                            }
                        }
                        reader.endObject()
                        if (channelId != null && channelId in wantedIds && url != null && url.startsWith("https://")) {
                            logoById.putIfAbsent(channelId, url)
                        }
                    }
                    reader.endArray()
                }
            }

            val parsed = wantedChannels.mapNotNull { ch ->
                logoById[ch.id]?.takeIf { it.isNotBlank() }?.let { ch.copy(logoUrl = it) }
            }
            if (parsed.isNotEmpty()) {
                val now = System.currentTimeMillis()
                cachedAtMs = now
                rebuildIndex(parsed)
                val file = File(context.applicationContext.filesDir, CACHE_FILE_NAME)
                AtomicFileHelper.writeTextAtomic(file, gson.toJson(CachePayload(now, parsed)))
            }
        } catch (_: Exception) {
            // Silent offline fallback; keep last-good cache.
        } finally {
            refreshInFlight.set(false)
        }
    }

    fun cacheSize(): Int = cachedEntries.size
}
