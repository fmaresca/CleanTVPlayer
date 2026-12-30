package com.frank.cleantvplayer.data

import android.content.Context
import com.frank.cleantvplayer.util.AtomicFileHelper
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

data class EpgGroup(
    val title: String,
    val channels: List<Channel>,
    val isFavorites: Boolean = false
)

data class EpgFetchResult(
    val status: Int,
    val authMode: String,
    val bodyClass: EpgTimestampNormalizer.BodyClass,
    val channels: Int,
    val programs: Int,
    val coveringNow: Int,
    val error: String? = null
)

sealed class EpgListItem {
    data class Header(
        val title: String,
        val count: Int,
        val isCollapsed: Boolean,
        val isFavorites: Boolean = false
    ) : EpgListItem()

    data class ChannelItem(
        val channel: Channel
    ) : EpgListItem()
}

object EpgCategoryHelper {
    const val FAVORITES_HEADER = "★ Favorites"
    const val OTHER_HEADER = "Other"
    const val EPG_TTL_MS = 15L * 60L * 1000L // 15 minutes
    const val MIN_FAILURE_BACKOFF_MS = 5L * 60L * 1000L // 5 minutes
    const val MAX_FAILURE_BACKOFF_MS = 60L * 60L * 1000L // 60 minutes

    private val META_TAGS = setOf("ALL", "FAVORITES")
    private val STRIP_SUFFIX_REGEX = Regex("\\b(fhd|uhd|hd|4k|sd|usa|us|uk|ca|east|west)\\b")
    private val NON_ALNUM_REGEX = Regex("[^a-z0-9\\s]")
    private val MULTI_SPACE_REGEX = Regex("\\s+")

    @Volatile var lastEpgLoadMs: Long = 0L
        private set
    @Volatile var lastEpgDate: String = ""
        private set
    @Volatile var lastCoveringNowCount: Int = 0
        private set
    @Volatile var lastTotalProgramsCount: Int = 0
        private set
    @Volatile var lastLoadSource: String = "none"
        private set
    @Volatile var lastLoadDurationMs: Long = 0L
        private set
    @Volatile var lastMedianTzDeltaHours: Double? = null
        private set
    @Volatile var lastFailureAtMs: Long = 0L
        private set
    @Volatile var consecutiveFailures: Int = 0
        private set
    @Volatile var lastMatchStats: String = ""
        private set

    private const val SNAPSHOT_FILE_NAME = "epg_last_good_snapshot.json"
    private const val TAGS_CACHE_FILE_NAME = "epg_tags_cache.json"
    private val ymdFormatThreadLocal = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue(): SimpleDateFormat = SimpleDateFormat("yyyy-MM-dd", Locale.US)
    }
    private val inFlightMutex = Mutex()
    private val snapshotGson = Gson()

    @Volatile private var inFlightDeferred: Deferred<List<EpgGroup>>? = null
    @Volatile private var cachedGroups: List<EpgGroup> = emptyList()
    @Volatile private var cachedFlatChannels: List<Channel> = emptyList()

    internal fun updateCachedGroups(groups: List<EpgGroup>) {
        cachedGroups = groups
        val flat = groups.flatMap { it.channels }.distinctBy { it.streamId }
        cachedFlatChannels = flat
        if (flat.isNotEmpty()) {
            GlobalSearchHelper.updateCachedProviderChannels(flat)
        }
    }

    fun needsLaunchRefresh(nowMs: Long = System.currentTimeMillis(), currentDate: String = todayDateStr()): Boolean {
        return cachedFlatChannels.isEmpty() || isStale(nowMs, currentDate)
    }

    fun preloadSnapshotIfEmpty(context: Context): List<EpgGroup> {
        if (cachedGroups.isNotEmpty()) return cachedGroups
        return loadSnapshot(context)
    }

    private data class EpgTagsDiskCache(
        val savedAtMs: Long = 0L,
        val tags: List<Tag> = emptyList()
    )

    private data class EpgSnapshot(
        val savedAtMs: Long = 0L,
        val date: String = "",
        val totalPrograms: Int = 0,
        val coveringNow: Int = 0,
        val groups: List<EpgGroup> = emptyList()
    )

    fun normalizeChannelName(raw: String): String {
        val step1 = raw.trim().lowercase().replace("&", " and ")
        val step2 = NON_ALNUM_REGEX.replace(step1, " ")
        val step3 = STRIP_SUFFIX_REGEX.replace(step2, " ")
        return MULTI_SPACE_REGEX.replace(step3, " ").trim()
    }

    fun yesterdayDateStr(): String {
        val cal = Calendar.getInstance()
        cal.add(Calendar.DAY_OF_YEAR, -1)
        return ymdFormatThreadLocal.get()?.format(cal.time).orEmpty()
    }

    fun todayDateStr(): String =
        ymdFormatThreadLocal.get()?.format(Date()).orEmpty()

    fun tomorrowDateStr(): String {
        val cal = Calendar.getInstance()
        cal.add(Calendar.DAY_OF_YEAR, 1)
        return ymdFormatThreadLocal.get()?.format(cal.time).orEmpty()
    }

    fun computeFailureBackoffMs(failures: Int): Long {
        if (failures <= 0) return 0L
        val mult = 1L shl (failures - 1).coerceAtMost(4)
        return (MIN_FAILURE_BACKOFF_MS * mult).coerceAtMost(MAX_FAILURE_BACKOFF_MS)
    }

    fun isInFailureBackoff(nowMs: Long = System.currentTimeMillis()): Boolean {
        if (consecutiveFailures <= 0 || lastFailureAtMs <= 0L) return false
        return (nowMs - lastFailureAtMs) < computeFailureBackoffMs(consecutiveFailures)
    }

    fun isStale(nowMs: Long = System.currentTimeMillis(), currentDate: String = todayDateStr()): Boolean {
        if (lastEpgLoadMs <= 0L) return true
        if (lastEpgDate.isNotEmpty() && lastEpgDate != currentDate) return true
        if (lastTotalProgramsCount <= 0) return true
        val ageMs = nowMs - lastEpgLoadMs
        if (ageMs > EPG_TTL_MS) return true
        // Honor TTL after a completed load so coveringNow==0 doesn't perpetually re-fetch on every resume.
        return false
    }

    fun markEpgLoaded(
        nowMs: Long = System.currentTimeMillis(),
        currentDate: String = todayDateStr(),
        totalPrograms: Int = 1,
        coveringNow: Int = 1
    ) {
        if (totalPrograms <= 0) return
        lastEpgLoadMs = nowMs
        lastEpgDate = currentDate
        lastTotalProgramsCount = totalPrograms
        lastCoveringNowCount = coveringNow
        consecutiveFailures = 0
        lastFailureAtMs = 0L
    }

    fun recordLoadFailure(nowMs: Long = System.currentTimeMillis()) {
        lastFailureAtMs = nowMs
        consecutiveFailures = (consecutiveFailures + 1).coerceAtMost(10)
    }

    fun formatDiagnosticsSummary(nowMs: Long = System.currentTimeMillis()): String {
        val ageMin = if (lastEpgLoadMs > 0L) ((nowMs - lastEpgLoadMs).coerceAtLeast(0L) / 60_000L) else -1L
        val ageLabel = if (ageMin >= 0L) "${ageMin}m" else "never"
        val tzShift = lastMedianTzDeltaHours?.let { String.format(Locale.US, " tzDelta=%.1fh", it) }.orEmpty()
        val match = if (lastMatchStats.isNotEmpty()) " $lastMatchStats" else ""
        val failInfo = if (consecutiveFailures > 0) " failBackoff=${consecutiveFailures}" else ""
        return "source=$lastLoadSource age=$ageLabel dur=${lastLoadDurationMs}ms programs=$lastTotalProgramsCount coveringNow=$lastCoveringNowCount$tzShift$match$failInfo ${StationInfoResolver.diagnosticsSummary()} tz=${java.util.TimeZone.getDefault().id}"
    }

    private fun computeMedianTzDeltaHours(channels: List<Channel>, nowMs: Long): Double? {
        val deltas = channels.flatMap { it.allRawPrograms() }
            .filter { it.startEpochMs > 0L }
            .map { (it.startEpochMs - nowMs).toDouble() / 3_600_000.0 }
            .sorted()
        if (deltas.isEmpty()) return null
        val mid = deltas.size / 2
        return if (deltas.size % 2 == 0) (deltas[mid - 1] + deltas[mid]) / 2.0 else deltas[mid]
    }

    private fun saveSnapshotAsync(context: Context, snapshot: EpgSnapshot) {
        if (snapshot.groups.isEmpty() || snapshot.totalPrograms <= 0) return
        val appCtx = context.applicationContext
        thread(name = "EpgSnapshotSave", isDaemon = true) {
            runCatching {
                val file = File(appCtx.filesDir, SNAPSHOT_FILE_NAME)
                AtomicFileHelper.writeTextAtomic(file, snapshotGson.toJson(snapshot))
            }
        }
    }

    fun loadSnapshot(context: Context): List<EpgGroup> {
        if (cachedGroups.isNotEmpty()) return cachedGroups
        return runCatching {
            val file = File(context.filesDir, SNAPSHOT_FILE_NAME)
            if (!file.exists()) return emptyList()
            val snap: EpgSnapshot = snapshotGson.fromJson(
                file.readText(Charsets.UTF_8),
                object : TypeToken<EpgSnapshot>() {}.type
            ) ?: return emptyList()
            if (snap.groups.isNotEmpty()) {
                updateCachedGroups(snap.groups)
                if (lastEpgLoadMs <= 0L && snap.savedAtMs > 0L) {
                    lastEpgLoadMs = snap.savedAtMs
                    lastEpgDate = snap.date
                    lastTotalProgramsCount = snap.totalPrograms
                    lastCoveringNowCount = snap.coveringNow
                }
            }
            snap.groups
        }.getOrDefault(emptyList())
    }

    fun getCachedGroups(): List<EpgGroup> = cachedGroups

    fun getCachedFlatChannels(): List<Channel> = cachedFlatChannels

    /**
     * Releases heavy in-memory EPG channel caches (and GlobalSearchHelper's mirrored provider list)
     * under severe memory pressure; re-loaded lazily from disk/network.
     * Note: tiny category tag metadata (cachedTags) is intentionally retained to avoid extra HTTP calls.
     */
    fun trimInMemoryCaches() {
        cachedGroups = emptyList()
        cachedFlatChannels = emptyList()
        runCatching { GlobalSearchHelper.updateCachedProviderChannels(emptyList()) }
    }

    /**
     * Step 3.5 (vc105): Enriches bare FavoriteRecord-derived channels with cached EPG programmes
     * so Home Favorite Live TV row & Favorites guide display current/next programme info.
     */
    fun enrichChannelsWithCachedEpg(
        channels: List<Channel>,
        fallbackPool: List<Channel> = getCachedFlatChannels()
    ): List<Channel> {
        if (channels.isEmpty() || fallbackPool.isEmpty()) return channels
        val byStreamId = HashMap<Int, Channel>()
        val byChannelId = HashMap<String, Channel>()
        val byNormName = HashMap<String, Channel>()
        for (c in fallbackPool) {
            if (c.allRawPrograms().isEmpty()) continue
            if (c.streamId > 0) byStreamId.putIfAbsent(c.streamId, c)
            c.channelId?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }?.let { byChannelId.putIfAbsent(it, c) }
            val nn = normalizeChannelName(c.name)
            if (nn.isNotEmpty()) byNormName.putIfAbsent(nn, c)
        }
        return channels.map { ch ->
            if (ch.allRawPrograms().isNotEmpty()) return@map ch
            val match = (if (ch.streamId > 0) byStreamId[ch.streamId] else null)
                ?: ch.channelId?.trim()?.lowercase()?.let { byChannelId[it] }
                ?: normalizeChannelName(ch.name).takeIf { it.isNotEmpty() }?.let { byNormName[it] }
            if (match != null) {
                ch.copy(
                    programs = match.allRawPrograms(),
                    schedules = emptyList(),
                    channelId = ch.channelId ?: match.channelId,
                    logoUrl = ch.logoUrl ?: match.logoUrl
                )
            } else ch
        }
    }

    /**
     * Step 3.3 (vc105): 4-step merge ladder:
     * streamId -> channelId (case-insensitive) -> normalized name (strip HD/FHD/4K, & -> and).
     */
    fun mergeDatedPrograms(
        baseChannels: List<Channel>,
        datedLists: List<List<Channel>>
    ): List<Channel> {
        if (baseChannels.isEmpty() || datedLists.all { it.isEmpty() }) return baseChannels
        val byStreamId = HashMap<Int, MutableList<EpgProgram>>()
        val byChannelId = HashMap<String, MutableList<EpgProgram>>()
        val byNormName = HashMap<String, MutableList<EpgProgram>>()
        for (list in datedLists) {
            for (ch in list) {
                val progs = ch.allRawPrograms()
                if (progs.isEmpty()) continue
                if (ch.streamId > 0) {
                    byStreamId.getOrPut(ch.streamId) { mutableListOf() }.addAll(progs)
                }
                val cid = ch.channelId?.trim()?.lowercase()
                if (!cid.isNullOrEmpty()) {
                    byChannelId.getOrPut(cid) { mutableListOf() }.addAll(progs)
                }
                val normName = normalizeChannelName(ch.name)
                if (normName.isNotEmpty()) {
                    byNormName.getOrPut(normName) { mutableListOf() }.addAll(progs)
                }
            }
        }
        var matchById = 0
        var matchByCid = 0
        var matchByName = 0
        val result = baseChannels.map { ch ->
            val baseProgs = ch.allRawPrograms()
            val extra = mutableListOf<EpgProgram>()
            if (ch.streamId > 0) {
                byStreamId[ch.streamId]?.let {
                    extra.addAll(it)
                    matchById++
                }
            }
            val cid = ch.channelId?.trim()?.lowercase()
            if (!cid.isNullOrEmpty()) {
                byChannelId[cid]?.let {
                    extra.addAll(it)
                    matchByCid++
                }
            }
            if (extra.isEmpty()) {
                val normName = normalizeChannelName(ch.name)
                if (normName.isNotEmpty()) {
                    byNormName[normName]?.let {
                        extra.addAll(it)
                        matchByName++
                    }
                }
            }
            if (extra.isEmpty() && ch.schedules.isEmpty()) {
                ch
            } else {
                val merged = (baseProgs + extra)
                    .distinctBy { prog ->
                        val pid = prog.id.trim()
                        if (pid.isNotEmpty()) "id:$pid" else "${prog.startEpochMs}|${prog.title.trim().lowercase()}"
                    }
                    .sortedBy { it.startEpochMs }
                ch.copy(programs = merged, schedules = emptyList())
            }
        }
        lastMatchStats = "matchId=$matchById matchCid=$matchByCid matchName=$matchByName"
        return result
    }

    suspend fun loadGroupedChannels(
        context: Context,
        apiClient: MediaApiClient,
        token: String,
        forceRetry: Boolean = false
    ): List<EpgGroup> {
        val nowCheckMs = System.currentTimeMillis()
        val today = todayDateStr()
        preloadSnapshotIfEmpty(context)
        if (!forceRetry && cachedGroups.isNotEmpty() && !isStale(nowCheckMs, today)) {
            lastLoadSource = "memory"
            return cachedGroups
        }
        if (!forceRetry && isInFailureBackoff(nowCheckMs) && cachedGroups.isNotEmpty()) {
            lastLoadSource = "disk_snapshot"
            return cachedGroups
        }

        // True in-flight Deferred coalescing: concurrent callers join 1 load instead of serializing.
        val deferred = inFlightMutex.withLock {
            inFlightDeferred?.takeIf { it.isActive } ?: run {
                coroutineScope {
                    val created = async {
                        performFreshGroupedLoad(context, apiClient, token, today)
                    }
                    inFlightDeferred = created
                    created
                }
            }
        }
        return try {
            deferred.await()
        } finally {
            inFlightMutex.withLock {
                if (inFlightDeferred === deferred && !deferred.isActive) {
                    inFlightDeferred = null
                }
            }
        }
    }

    fun shouldFetchYesterday(
        hourOfDay: Int = Calendar.getInstance().get(Calendar.HOUR_OF_DAY),
        coldCacheOrEmptyNow: Boolean = (lastEpgLoadMs == 0L || lastCoveringNowCount == 0)
    ): Boolean {
        return hourOfDay in 0..3 || coldCacheOrEmptyNow
    }

    @Volatile private var cachedTags: List<Tag> = emptyList()
    @Volatile private var cachedTagsAtMs: Long = 0L
    @Volatile private var tagsDiskLoaded: Boolean = false
    internal const val TAGS_CACHE_TTL_MS = 30L * 60L * 1000L

    internal fun isTagsCacheFresh(savedAtMs: Long, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (savedAtMs <= 0L) return false
        return (nowMs - savedAtMs) in 0L..TAGS_CACHE_TTL_MS
    }

    private fun loadTagsCacheFromDiskIfNeeded(context: Context) {
        if (tagsDiskLoaded) return
        synchronized(this) {
            if (tagsDiskLoaded) return
            tagsDiskLoaded = true
            runCatching {
                val file = File(context.applicationContext.filesDir, TAGS_CACHE_FILE_NAME)
                if (!file.exists()) return
                val parsed = snapshotGson.fromJson(file.readText(Charsets.UTF_8), EpgTagsDiskCache::class.java)
                if (parsed != null && parsed.tags.isNotEmpty() && isTagsCacheFresh(parsed.savedAtMs)) {
                    cachedTags = parsed.tags
                    cachedTagsAtMs = parsed.savedAtMs
                }
            }
        }
    }

    private fun saveTagsCacheAsync(context: Context, tags: List<Tag>, savedAtMs: Long) {
        if (tags.isEmpty()) return
        val appCtx = context.applicationContext
        thread(name = "daotv-epg-tags-save", isDaemon = true) {
            runCatching {
                val file = File(appCtx.filesDir, TAGS_CACHE_FILE_NAME)
                AtomicFileHelper.writeTextAtomic(
                    file,
                    snapshotGson.toJson(EpgTagsDiskCache(savedAtMs = savedAtMs, tags = tags))
                )
            }
        }
    }

    internal fun writeTagsCacheForTest(file: File, tags: List<Tag>, savedAtMs: Long) {
        AtomicFileHelper.writeTextAtomic(
            file,
            snapshotGson.toJson(EpgTagsDiskCache(savedAtMs = savedAtMs, tags = tags))
        )
    }

    internal fun readTagsCacheFreshForTest(file: File, nowMs: Long): List<Tag> {
        if (!file.exists()) return emptyList()
        val parsed = snapshotGson.fromJson(file.readText(Charsets.UTF_8), EpgTagsDiskCache::class.java) ?: return emptyList()
        return if (parsed.tags.isNotEmpty() && isTagsCacheFresh(parsed.savedAtMs, nowMs)) parsed.tags else emptyList()
    }

    private suspend fun performFreshGroupedLoad(
        context: Context,
        apiClient: MediaApiClient,
        token: String,
        today: String
    ): List<EpgGroup> = coroutineScope {
        loadTagsCacheFromDiskIfNeeded(context)
        val startMs = System.currentTimeMillis()
        var httpCalls = 0
        val channelsDeferred = async {
            httpCalls++
            apiClient.getLiveChannels(token)
        }
        val needTags = cachedTags.isEmpty() || !isTagsCacheFresh(cachedTagsAtMs, startMs)
        val tagsDeferred = if (needTags) {
            async {
                httpCalls++
                apiClient.getEpgTags(token)
            }
        } else null
        val tomorrow = tomorrowDateStr()
        // Fetch yesterday during early-morning rollover (00:00–03:59) or cold-cache / empty-Now loads.
        val epgYesterdayDeferred = if (shouldFetchYesterday()) {
            async {
                httpCalls++
                apiClient.getEpgV3(token, yesterdayDateStr())
            }
        } else null
        val epgTodayDeferred = async {
            httpCalls++
            apiClient.getEpgV3(token, today)
        }
        val epgTomorrowDeferred = async {
            httpCalls++
            apiClient.getEpgV3(token, tomorrow)
        }

        val rawChannels = channelsDeferred.await()
        if (rawChannels.isEmpty()) {
            recordLoadFailure()
            val snap = loadSnapshot(context)
            if (snap.isNotEmpty()) lastLoadSource = "disk_snapshot"
            return@coroutineScope snap
        }
        val tags = if (tagsDeferred != null) {
            tagsDeferred.await().also { fetched ->
                if (fetched.isNotEmpty()) {
                    val savedAt = System.currentTimeMillis()
                    cachedTags = fetched
                    cachedTagsAtMs = savedAt
                    saveTagsCacheAsync(context, fetched, savedAt)
                }
            }.ifEmpty { cachedTags }
        } else {
            cachedTags
        }
        var epgYesterday = epgYesterdayDeferred?.await().orEmpty()
        val epgToday = epgTodayDeferred.await()
        val epgTomorrow = epgTomorrowDeferred.await()

        var merged = EpgSanitizer.sanitizeChannels(
            mergeDatedPrograms(rawChannels, listOf(epgYesterday, epgToday, epgTomorrow))
        )
        val nowMs = System.currentTimeMillis()
        var totalPrograms = merged.sumOf { it.allRawPrograms().size }
        var coveringNow = merged.count { EpgSanitizer.currentProgram(it, nowMs) != null }
        // Fix one-load lag: if yesterday wasn't fetched up front and coveringNow == 0, fetch it on THIS load.
        if (epgYesterdayDeferred == null && coveringNow == 0 && totalPrograms > 0) {
            httpCalls++
            epgYesterday = apiClient.getEpgV3(token, yesterdayDateStr())
            if (epgYesterday.isNotEmpty()) {
                merged = EpgSanitizer.sanitizeChannels(
                    mergeDatedPrograms(rawChannels, listOf(epgYesterday, epgToday, epgTomorrow))
                )
                totalPrograms = merged.sumOf { it.allRawPrograms().size }
                coveringNow = merged.count { EpgSanitizer.currentProgram(it, nowMs) != null }
            }
        }
        lastLoadDurationMs = (nowMs - startMs).coerceAtLeast(0L)
        lastMedianTzDeltaHours = if (coveringNow == 0 && totalPrograms > 0) {
            computeMedianTzDeltaHours(merged, nowMs)
        } else null

        // Poison guard: channels > 0 with totalPrograms == 0 MUST NOT overwrite good cache/snapshot.
        if (totalPrograms == 0) {
            recordLoadFailure(nowMs)
            val snap = loadSnapshot(context)
            if (snap.isNotEmpty() && lastTotalProgramsCount > 0) {
                lastLoadSource = "disk_snapshot"
                return@coroutineScope snap
            }
            val favRepo = FavoritesRepository.getInstance(context)
            lastLoadSource = "live_empty_epg"
            return@coroutineScope groupChannels(merged, tags) { favRepo.isFavorite("LIVE", it.id) }
        }

        markEpgLoaded(nowMs, today, totalPrograms = totalPrograms, coveringNow = coveringNow)
        lastLoadSource = "live"

        val favRepo = FavoritesRepository.getInstance(context)
        val groups = groupChannels(merged, tags) { favRepo.isFavorite("LIVE", it.id) }
        if (groups.isNotEmpty()) {
            updateCachedGroups(groups)
            saveSnapshotAsync(
                context,
                EpgSnapshot(
                    savedAtMs = nowMs,
                    date = today,
                    totalPrograms = totalPrograms,
                    coveringNow = coveringNow,
                    groups = groups
                )
            )
        }
        groups
    }

    internal fun groupChannels(
        channels: List<Channel>,
        tags: List<Tag>,
        isFavorite: (Channel) -> Boolean
    ): List<EpgGroup> {
        val canonicalByKey = LinkedHashMap<String, String>()
        val tagOrder = mutableListOf<String>()
        for (tag in tags) {
            val label = tag.name.ifBlank { tag.id }.trim()
            if (label.isBlank()) continue
            val upper = label.uppercase()
            if (upper in META_TAGS) continue
            if (!tagOrder.contains(label)) tagOrder.add(label)
            canonicalByKey.putIfAbsent(label.lowercase(), label)
            val paramKey = tag.id.trim().replace('_', ' ').lowercase()
            if (paramKey.isNotBlank()) {
                canonicalByKey.putIfAbsent(paramKey, label)
            }
        }

        val favoriteChannels = mutableListOf<Channel>()
        val categorized = LinkedHashMap<String, MutableList<Channel>>()
        for (tagName in tagOrder) {
            categorized[tagName] = mutableListOf()
        }
        val otherChannels = mutableListOf<Channel>()

        for (ch in channels) {
            if (isFavorite(ch)) {
                favoriteChannels.add(ch)
                continue
            }
            val category = resolveCategory(ch, canonicalByKey)
            if (category != null) {
                categorized.getOrPut(category) { mutableListOf() }.add(ch)
            } else {
                otherChannels.add(ch)
            }
        }

        val result = mutableListOf<EpgGroup>()
        if (favoriteChannels.isNotEmpty()) {
            result.add(EpgGroup(FAVORITES_HEADER, favoriteChannels, isFavorites = true))
        }
        for ((cat, list) in categorized) {
            if (list.isNotEmpty()) {
                result.add(EpgGroup(cat, list))
            }
        }
        if (otherChannels.isNotEmpty()) {
            result.add(EpgGroup(OTHER_HEADER, otherChannels))
        }
        return result
    }

    private fun resolveCategory(ch: Channel, canonicalByKey: Map<String, String>): String? {
        val rawStreamType = ch.streamType?.trim()?.takeIf { it.isNotBlank() && !it.all(Char::isDigit) }
        if (rawStreamType != null) {
            return canonicalByKey[rawStreamType.lowercase()] ?: rawStreamType
        }
        val rawTags = ch.tags?.split(',')
            ?.map { it.trim() }
            ?.filter { it.isNotBlank() }
            .orEmpty()
        for (tag in rawTags) {
            val canonical = canonicalByKey[tag.lowercase()]
            if (canonical != null) return canonical
        }
        return rawTags.firstOrNull()?.uppercase()
    }

    fun flattenGroups(
        groups: List<EpgGroup>,
        collapsedHeaders: Set<String>
    ): List<EpgListItem> {
        val items = mutableListOf<EpgListItem>()
        for (group in groups) {
            val isCollapsed = collapsedHeaders.contains(group.title)
            items.add(EpgListItem.Header(group.title, group.channels.size, isCollapsed, group.isFavorites))
            if (!isCollapsed) {
                for (ch in group.channels) {
                    items.add(EpgListItem.ChannelItem(ch))
                }
            }
        }
        return items
    }
}
