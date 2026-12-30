package com.frank.cleantvplayer.data

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

data class FavoriteRecord(
    val id: String,
    val title: String,
    val type: String, // "LIVE", "MOVIE", "SERIES"
    val streamId: Int? = null,
    val posterUrl: String? = null,
    val backdropUrl: String? = null,
    val streamUrl: String? = null,
    val addedTimestamp: Long = System.currentTimeMillis(),
    val userInitiated: Boolean? = null,
    val pinned: Boolean = false,
    val sortOrder: Int? = null
)

class FavoritesRepository private constructor(context: Context) {
    private val appContext = context.applicationContext
    private val file = File(appContext.filesDir, "favorites.json")
    private val pendingFile = File(appContext.filesDir, "pending_favorite_sync.json")
    private val gson = Gson()
    private val favoritesMap = LinkedHashMap<String, FavoriteRecord>()
    private val pendingOpsMap = LinkedHashMap<String, PendingFavoriteOp>()
    private val coroutineScope = CoroutineScope(Dispatchers.IO)
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val isNotifyingListeners = java.util.concurrent.atomic.AtomicBoolean(false)
    private val pendingNotify = java.util.concurrent.atomic.AtomicBoolean(false)
    private val batchDepth = java.util.concurrent.atomic.AtomicInteger(0)
    private val batchDirty = java.util.concurrent.atomic.AtomicBoolean(false)
    private val removedTombstones = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val tombstonesFile by lazy { java.io.File(appContext.filesDir, "favorite_tombstones.json") }
    private val TOMBSTONE_TTL_MS = 7L * 24L * 60L * 60L * 1000L // 7 days
    @Volatile
    private var tombstonesLoaded = false

    data class SyncSummary(
        val localOnly: Boolean = false,
        val pushedCount: Int = 0,
        val pushFailedCount: Int = 0,
        val addedCount: Int = 0,
        val removedCount: Int = 0,
        val isAuthoritativePull: Boolean = false,
        val errorMessage: String? = null
    ) {
        val changed: Boolean get() = addedCount > 0 || removedCount > 0
    }

    init {
        loadFromFile()
        loadPendingFromFile()
        ensureTombstonesLoaded()
        cleanupSpuriousAutoImportedVodFavoritesOnce()
    }

    /**
     * Step 1 (vc98): Safe non-destructive migration.
     * Legacy vc96 FavoriteRecord entries have userInitiated == null.
     * NEVER wipe non-LIVE favorites — back up favorites.json first, then mark legacy
     * records userInitiated = true so all legitimate VOD & LIVE favorites are preserved.
     * Spurious stars are prevented going forward by:
     *   (a) "IMDb " rating prefix in Models.kt (no star glyph),
     *   (b) removal of homeCategories header-contains-"favorite" auto-import in reconcileFavorites(),
     *   (c) type-safe isFavorite(expectedType, id) across all callers.
     */
    @Synchronized
    private fun cleanupSpuriousAutoImportedVodFavoritesOnce() {
        val prefs = appContext.getSharedPreferences("daotv_favorites_meta", Context.MODE_PRIVATE)
        if (prefs.getBoolean("legacy_user_initiated_backfill_v98_done", false)) return
        val needsBackfill = favoritesMap.values.any { it.userInitiated == null }
        if (needsBackfill) {
            var backupSaved = false
            runCatching {
                val backupFile = File(appContext.filesDir, "favorites.pre_v98.bak")
                if (file.exists() && !backupFile.exists()) {
                    file.copyTo(backupFile, overwrite = false)
                    backupSaved = true
                } else if (backupFile.exists()) {
                    backupSaved = true
                }
            }.onFailure { err ->
                android.util.Log.w("FavoritesRepository", "Failed to save favorites.pre_v98.bak: ${err.message}")
            }
            var migratedCount = 0
            for (key in favoritesMap.keys.toList()) {
                val rec = favoritesMap[key] ?: continue
                if (rec.userInitiated == null) {
                    favoritesMap[key] = rec.copy(userInitiated = true)
                    migratedCount++
                }
            }
            if (migratedCount > 0) {
                persistToFile()
            }
        }
        prefs.edit().putBoolean("legacy_user_initiated_backfill_v98_done", true).apply()
    }

    fun addChangeListener(listener: () -> Unit) {
        listeners.addIfAbsent(listener)
    }

    fun removeChangeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    fun tombstoneKey(type: String, id: String): String = "${type.trim().uppercase()}:${id.trim()}"

    private fun ensureTombstonesLoaded() {
        if (tombstonesLoaded) return
        synchronized(removedTombstones) {
            if (tombstonesLoaded) return
            loadTombstonesFromFile()
            tombstonesLoaded = true
        }
    }

    @Volatile
    private var tombstonesQuarantined = false

    private fun loadTombstonesFromFile() {
        if (!tombstonesFile.exists()) return
        val raw = try {
            tombstonesFile.readText(Charsets.UTF_8)
        } catch (e: Exception) {
            // Transient IO error: keep file untouched and suppress overwrite.
            android.util.Log.w("FavoritesRepository", "Failed reading favorite_tombstones.json: ${e.message}")
            tombstonesQuarantined = true
            return
        }
        if (raw.isBlank()) return
        try {
            val mapType = object : com.google.gson.reflect.TypeToken<Map<String, Long>>() {}.type
            val loaded: Map<String, Long>? = gson.fromJson(raw, mapType)
            if (loaded == null) {
                com.frank.cleantvplayer.util.AtomicFileHelper.quarantineFile(tombstonesFile)
                tombstonesQuarantined = true
                return
            }
            val nowMs = System.currentTimeMillis()
            loaded.forEach { (k, ts) ->
                if (ts > 0L && (nowMs - ts) <= TOMBSTONE_TTL_MS) {
                    removedTombstones[k] = ts
                }
            }
        } catch (e: Exception) {
            android.util.Log.w("FavoritesRepository", "Corrupt favorite_tombstones.json; quarantining: ${e.message}")
            com.frank.cleantvplayer.util.AtomicFileHelper.quarantineFile(tombstonesFile)
            tombstonesQuarantined = true
        }
    }

    private fun persistTombstonesToFile() {
        if (tombstonesQuarantined && removedTombstones.isEmpty()) return
        runCatching {
            val nowMs = System.currentTimeMillis()
            val pruned = removedTombstones.filterValues { (nowMs - it) <= TOMBSTONE_TTL_MS }
            removedTombstones.keys.retainAll(pruned.keys)
            com.frank.cleantvplayer.util.AtomicFileHelper.writeTextAtomic(
                tombstonesFile,
                gson.toJson(pruned)
            )
            tombstonesQuarantined = false
        }
    }

    fun recordTombstone(type: String, id: String, nowMs: Long = System.currentTimeMillis()) {
        if (id.isBlank()) return
        ensureTombstonesLoaded()
        removedTombstones[tombstoneKey(type, id)] = nowMs
        persistTombstonesToFile()
    }

    fun clearTombstone(type: String, id: String) {
        ensureTombstonesLoaded()
        if (removedTombstones.remove(tombstoneKey(type, id)) != null) {
            persistTombstonesToFile()
        }
    }

    fun isRecentlyRemoved(type: String, id: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        ensureTombstonesLoaded()
        val key = tombstoneKey(type, id)
        val ts = removedTombstones[key] ?: return false
        if ((nowMs - ts) > TOMBSTONE_TTL_MS) {
            removedTombstones.remove(key)
            persistTombstonesToFile()
            return false
        }
        return true
    }

    fun beginBatch() {
        batchDepth.incrementAndGet()
    }

    fun endBatch() {
        val remaining = batchDepth.decrementAndGet().coerceAtLeast(0)
        if (remaining == 0 && batchDirty.getAndSet(false)) {
            notifyListeners()
        }
    }

    private fun notifyListeners() {
        if (batchDepth.get() > 0) {
            batchDirty.set(true)
            return
        }
        pendingNotify.set(true)
        if (!isNotifyingListeners.compareAndSet(false, true)) return

        val mainLooper = runCatching { android.os.Looper.getMainLooper() }.getOrNull()
        val drain: () -> Unit = {
            try {
                while (pendingNotify.getAndSet(false)) {
                    val snapshot = listeners.toList()
                    snapshot.forEach { runCatching { it() } }
                }
            } finally {
                isNotifyingListeners.set(false)
                if (pendingNotify.get() && isNotifyingListeners.compareAndSet(false, true)) {
                    if (mainLooper != null) {
                        android.os.Handler(mainLooper).post {
                            try {
                                while (pendingNotify.getAndSet(false)) {
                                    val snapshot = listeners.toList()
                                    snapshot.forEach { runCatching { it() } }
                                }
                            } finally {
                                isNotifyingListeners.set(false)
                            }
                        }
                    } else {
                        isNotifyingListeners.set(false)
                    }
                }
            }
        }
        if (mainLooper != null && android.os.Looper.myLooper() != mainLooper) {
            android.os.Handler(mainLooper).post(drain)
        } else {
            drain()
        }
    }

    @Volatile private var favoritesQuarantined = false
    @Volatile private var pendingQuarantined = false

    @Synchronized
    private fun loadFromFile() {
        val result = com.frank.cleantvplayer.util.AtomicFileHelper.readJsonListWithRecovery(
            file,
            gson,
            FavoriteRecord::class.java
        )
        favoritesQuarantined = result.quarantined && result.quarantinedFile == null
        if (!result.quarantined) {
            favoritesMap.clear()
            result.items.forEach { favoritesMap[it.id] = it }
        }
    }

    @Synchronized
    private fun persistToFile() {
        if (favoritesQuarantined) return
        try {
            val list = favoritesMap.values.toList()
            val json = gson.toJson(list)
            com.frank.cleantvplayer.util.AtomicFileHelper.writeTextAtomic(file, json)
        } catch (t: Throwable) {
            t.printStackTrace()
        }
    }

    internal fun replaceAllFavorites(records: List<FavoriteRecord>) {
        synchronized(this) {
            favoritesQuarantined = false
            favoritesMap.clear()
            records.forEach { rec ->
                if (rec.id.isNotBlank()) {
                    favoritesMap[rec.id] = rec
                }
            }
            persistToFile()
        }
        notifyListeners()
    }

    @Synchronized
    private fun loadPendingFromFile() {
        val result = com.frank.cleantvplayer.util.AtomicFileHelper.readJsonListWithRecovery(
            pendingFile,
            gson,
            PendingFavoriteOp::class.java
        )
        pendingQuarantined = result.quarantined && result.quarantinedFile == null
        if (!result.quarantined) {
            pendingOpsMap.clear()
            result.items.forEach { op ->
                pendingOpsMap[pendingOpKey(op.type, op.streamId)] = op
            }
        }
    }

    @Synchronized
    private fun persistPendingToFile() {
        if (pendingQuarantined) return
        try {
            com.frank.cleantvplayer.util.AtomicFileHelper.writeTextAtomic(
                pendingFile,
                gson.toJson(pendingOpsMap.values.toList())
            )
        } catch (t: Throwable) {
            t.printStackTrace()
        }
    }

    @Synchronized
    fun hasPendingSync(): Boolean = pendingOpsMap.isNotEmpty()

    @Synchronized
    fun isFavorite(expectedType: String, id: String): Boolean {
        val rec = favoritesMap[id] ?: return false
        val recType = rec.type.uppercase()
        val exp = expectedType.uppercase()
        if (exp == "LIVE") return recType == "LIVE"
        if (recType == "LIVE") return false
        return recType == exp || (exp == "EPISODE" && recType == "SERIES")
    }

    @Synchronized
    fun getAllFavoriteRecords(): List<FavoriteRecord> {
        return favoritesMap.values.toList().sortedByDescending {
            if (it.addedTimestamp > 0L) it.addedTimestamp else Long.MIN_VALUE
        }
    }

    @Synchronized
    fun getNonLiveFavoriteMediaItems(): List<MediaItem> {
        return getAllFavoriteRecords()
            .filter { !it.type.equals("LIVE", ignoreCase = true) }
            .map { rec ->
                MediaItem(
                    code = rec.streamId,
                    rawId = rec.id,
                    title = rec.title,
                    cover = rec.posterUrl,
                    background = rec.backdropUrl,
                    streamUrl = rec.streamUrl,
                    explicitType = rec.type
                )
            }
    }

    @Synchronized
    fun isPinned(id: String): Boolean = favoritesMap[id]?.pinned == true

    @Synchronized
    fun getSortRank(id: String): Int = favoritesMap[id]?.sortOrder ?: Int.MAX_VALUE

    @Synchronized
    fun togglePinned(id: String): Boolean {
        val existing = favoritesMap[id] ?: return false
        val newPinned = !existing.pinned
        val nextOrder = if (newPinned) {
            val minPinned = favoritesMap.values
                .filter { it.pinned && it.sortOrder != null && it.sortOrder != Int.MAX_VALUE }
                .minOfOrNull { it.sortOrder!! } ?: 0
            (minPinned - 1).coerceAtLeast(0)
        } else {
            Int.MAX_VALUE
        }
        favoritesMap[id] = existing.copy(pinned = newPinned, sortOrder = nextOrder)
        normalizeLiveSortOrdersLocked()
        persistToFile()
        notifyListeners()
        return newPinned
    }

    @Synchronized
    fun moveFavoriteUp(id: String): Boolean = moveFavoriteBy(id, -1)

    @Synchronized
    fun moveFavoriteDown(id: String): Boolean = moveFavoriteBy(id, +1)

    private fun moveFavoriteBy(id: String, delta: Int): Boolean {
        val ordered = filterAndSortLiveRecords(favoritesMap.values).toMutableList()
        val idx = ordered.indexOfFirst { it.id == id }
        val target = idx + delta
        if (idx < 0 || target !in ordered.indices) return false
        // Only reorder within the same pinned/unpinned group
        if (ordered[idx].pinned != ordered[target].pinned) return false
        val tmp = ordered[idx]
        ordered[idx] = ordered[target]
        ordered[target] = tmp
        ordered.forEachIndexed { i, rec ->
            favoritesMap[rec.id] = rec.copy(sortOrder = i)
        }
        persistToFile()
        notifyListeners()
        return true
    }

    private fun normalizeLiveSortOrdersLocked() {
        val ordered = filterAndSortLiveRecords(favoritesMap.values)
        ordered.forEachIndexed { i, rec ->
            favoritesMap[rec.id] = rec.copy(sortOrder = i)
        }
    }

    @Synchronized
    fun getFavoriteLiveChannelRecords(): List<FavoriteRecord> =
        filterAndSortLiveRecords(favoritesMap.values)

    @Synchronized
    fun getFavoriteLiveChannels(): List<Channel> =
        filterAndSortLiveChannels(favoritesMap.values)

    private fun nextLiveSortOrderLocked(): Int {
        val existingOrders = favoritesMap.values
            .filter { it.type.equals("LIVE", ignoreCase = true) && it.sortOrder != null && it.sortOrder != Int.MAX_VALUE }
            .map { it.sortOrder!! }
        return if (existingOrders.isEmpty()) Int.MAX_VALUE else (existingOrders.max() + 1)
    }

    fun addFavorite(item: MediaItem, token: String? = null) {
        val record = synchronized(this) {
            val existing = favoritesMap[item.id]
            val rec = FavoriteRecord(
                id = item.id,
                title = item.title,
                type = item.type,
                streamId = item.streamId,
                posterUrl = item.posterUrl,
                backdropUrl = item.backdropUrl,
                streamUrl = item.streamUrl,
                addedTimestamp = System.currentTimeMillis(),
                userInitiated = true,
                pinned = existing?.pinned ?: false,
                sortOrder = existing?.sortOrder ?: if (item.type.equals("LIVE", ignoreCase = true)) nextLiveSortOrderLocked() else null
            )
            favoritesMap[rec.id] = rec
            clearTombstone(rec.type, rec.id)
            persistToFile()
            rec
        }
        notifyListeners()
        syncToProvider(record, action = 1, token = token)
    }

    fun addFavoriteChannel(channel: Channel, token: String? = null) {
        val record = synchronized(this) {
            val existing = favoritesMap[channel.id]
            val rec = FavoriteRecord(
                id = channel.id,
                title = channel.name,
                type = "LIVE",
                streamId = channel.streamId,
                posterUrl = channel.logoUrl,
                backdropUrl = channel.logoUrl,
                streamUrl = channel.streamUrl,
                addedTimestamp = System.currentTimeMillis(),
                userInitiated = true,
                pinned = existing?.pinned ?: false,
                sortOrder = existing?.sortOrder ?: nextLiveSortOrderLocked()
            )
            favoritesMap[rec.id] = rec
            clearTombstone("LIVE", rec.id)
            persistToFile()
            rec
        }
        notifyListeners()
        syncToProvider(record, action = 1, token = token)
    }

    fun removeFavorite(id: String, token: String? = null) {
        val removed = synchronized(this) {
            val rec = favoritesMap.remove(id)
            if (rec != null) {
                recordTombstone(rec.type, rec.id)
                persistToFile()
            }
            rec
        }
        if (removed != null) {
            notifyListeners()
            syncToProvider(removed, action = 2, token = token)
        }
    }

    fun toggleFavorite(item: MediaItem, token: String? = null): Boolean {
        return if (isFavorite(item.type, item.id)) {
            removeFavorite(item.id, token)
            false
        } else {
            addFavorite(item, token)
            true
        }
    }

    fun toggleFavoriteChannel(channel: Channel, token: String? = null): Boolean {
        return if (isFavorite("LIVE", channel.id)) {
            removeFavorite(channel.id, token)
            false
        } else {
            addFavoriteChannel(channel, token)
            true
        }
    }

    private fun resolveToken(token: String?): String {
        return token?.takeIf { it.isNotBlank() } ?: runCatching { AuthRepository(appContext).token }.getOrDefault("")
    }

    @Synchronized
    private fun enqueuePendingOp(record: FavoriteRecord, action: Int): PendingFavoriteOp? {
        val sId = record.streamId ?: return null
        if (sId <= 0) return null
        val op = PendingFavoriteOp(
            id = record.id,
            streamId = sId,
            type = record.type.uppercase(),
            action = action,
            timestampMs = System.currentTimeMillis()
        )
        coalescePendingOp(pendingOpsMap, op)
        persistPendingToFile()
        return op
    }

    @Synchronized
    private fun completePendingOp(op: PendingFavoriteOp) {
        val key = pendingOpKey(op.type, op.streamId)
        val current = pendingOpsMap[key]
        if (current != null && current.timestampMs == op.timestampMs && current.action == op.action) {
            pendingOpsMap.remove(key)
            persistPendingToFile()
        }
    }

    private fun buildFavoriteRequest(type: String, streamId: Int): FavoriteRequest {
        val upper = type.uppercase()
        val typeCode = when (upper) {
            "LIVE" -> 1
            "SERIES" -> 2
            else -> 0
        }
        return FavoriteRequest(
            stream_id = if (upper == "LIVE") streamId else 0,
            title_id = if (upper != "LIVE") streamId else 0,
            title_type = typeCode
        )
    }

    private fun syncToProvider(record: FavoriteRecord, action: Int, token: String?) {
        if (com.frank.cleantvplayer.util.FallbackPreferences.isLocalFavoritesCacheEnabled(appContext)) {
            return
        }
        val sId = record.streamId
        if (sId == null || sId <= 0) {
            android.util.Log.w("FavoritesRepository", "Skipping provider favorite sync for ${record.id}: missing streamId")
            return
        }
        val pendingOp = enqueuePendingOp(record, action) ?: return
        val resolvedToken = resolveToken(token)
        if (resolvedToken.isBlank()) return
        coroutineScope.launch {
            try {
                val client = MediaApiClient.getInstance(appContext)
                val req = buildFavoriteRequest(record.type, sId)
                val resp = client.saveOrRemoveFavorite(resolvedToken, req, action)
                if (resp != null && !resp.isExplicitFailure()) {
                    completePendingOp(pendingOp)
                } else if (resp != null && resp.isExplicitFailure()) {
                    android.util.Log.w("FavoritesRepository", "Provider rejected favorite ${record.id}: ${resp.message}")
                    var rolledBack = false
                    var showSkipRejectToast = false
                    synchronized(this@FavoritesRepository) {
                        val key = pendingOpKey(pendingOp.type, pendingOp.streamId)
                        val currentOp = pendingOpsMap[key]
                        val hasNewerOp = currentOp != null &&
                            (currentOp.timestampMs != pendingOp.timestampMs || currentOp.action != pendingOp.action)
                        val isStillOptimistic = if (action == 1) {
                            favoritesMap.containsKey(record.id)
                        } else {
                            !favoritesMap.containsKey(record.id)
                        }
                        if (hasNewerOp || !isStillOptimistic) {
                            completePendingOp(pendingOp)
                            if (!isStillOptimistic && !hasNewerOp) {
                                showSkipRejectToast = true
                            }
                        } else {
                            completePendingOp(pendingOp)
                            if (action == 1) {
                                favoritesMap.remove(record.id)
                            } else {
                                favoritesMap[record.id] = record
                            }
                            persistToFile()
                            rolledBack = true
                        }
                    }
                    if (rolledBack) {
                        notifyListeners()
                        com.frank.cleantvplayer.tv.HomeScreenSyncManager.triggerSync(appContext, "fav_rollback")
                        withContext(Dispatchers.Main) {
                            val reason = resp.message?.takeIf { it.isNotBlank() }?.let { ": $it" } ?: ""
                            android.widget.Toast.makeText(
                                appContext,
                                "Server rejected favorite update$reason — reverted",
                                android.widget.Toast.LENGTH_SHORT
                            ).show()
                        }
                    } else if (showSkipRejectToast) {
                        withContext(Dispatchers.Main) {
                            val reason = resp.message?.takeIf { it.isNotBlank() }?.let { ": $it" } ?: ""
                            android.widget.Toast.makeText(
                                appContext,
                                "Server rejected favorite update$reason",
                                android.widget.Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                } else {
                    android.util.Log.w("FavoritesRepository", "Provider favorite sync failed for ${record.id}: null response")
                    withContext(Dispatchers.Main) {
                        android.widget.Toast.makeText(
                            appContext,
                            "Favorites saved locally; will retry server sync",
                            android.widget.Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            } catch (e: Exception) {
                android.util.Log.w("FavoritesRepository", "Provider favorite sync error for ${record.id}: ${e.message}")
                withContext(Dispatchers.Main) {
                    android.widget.Toast.makeText(
                        appContext,
                        "Favorites saved locally; will retry server sync",
                        android.widget.Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    suspend fun flushPendingSync(token: String? = null): SyncSummary = withContext(Dispatchers.IO) {
        if (com.frank.cleantvplayer.util.FallbackPreferences.isLocalFavoritesCacheEnabled(appContext)) {
            return@withContext SyncSummary(localOnly = true)
        }
        val resolvedToken = resolveToken(token)
        if (resolvedToken.isBlank()) {
            return@withContext SyncSummary(errorMessage = "Not signed in")
        }
        val snapshot = synchronized(this@FavoritesRepository) { pendingOpsMap.values.toList() }
        if (snapshot.isEmpty()) {
            return@withContext SyncSummary()
        }
        val client = MediaApiClient.getInstance(appContext)
        var pushed = 0
        var failed = 0
        for (op in snapshot) {
            val req = buildFavoriteRequest(op.type, op.streamId)
            val resp = try {
                client.saveOrRemoveFavorite(resolvedToken, req, op.action)
            } catch (_: Exception) {
                null
            }
            if (resp != null && !resp.isExplicitFailure()) {
                completePendingOp(op)
                pushed++
            } else {
                failed++
            }
        }
        SyncSummary(pushedCount = pushed, pushFailedCount = failed)
    }

    suspend fun syncWithServer(
        token: String? = null,
        loadedChannels: List<Channel> = emptyList(),
        homeCategories: List<MediaCategory> = emptyList()
    ): SyncSummary = withContext(Dispatchers.IO) {
        if (com.frank.cleantvplayer.util.FallbackPreferences.isLocalFavoritesCacheEnabled(appContext)) {
            return@withContext SyncSummary(localOnly = true)
        }
        val resolvedToken = resolveToken(token)
        if (resolvedToken.isBlank()) {
            return@withContext SyncSummary(errorMessage = "Not signed in")
        }

        val flushSummary = flushPendingSync(resolvedToken)
        val serverResult = try {
            MediaApiClient.getInstance(appContext).getServerFavorites(resolvedToken)
        } catch (e: Exception) {
            ServerFavoritesResult(isAuthoritative = false, entries = emptyList(), errorMessage = e.message)
        }

        val mergeCounts = synchronized(this@FavoritesRepository) {
            val res = reconcileFavorites(
                favoritesMap = favoritesMap,
                pendingOps = pendingOpsMap.values,
                serverResult = serverResult,
                loadedChannels = loadedChannels,
                homeCategories = homeCategories,
                isTombstoned = { t, id -> isRecentlyRemoved(t, id) }
            )
            if (res.first > 0 || res.second > 0) {
                persistToFile()
            }
            res
        }
        if (mergeCounts.first > 0 || mergeCounts.second > 0) {
            notifyListeners()
        }

        SyncSummary(
            localOnly = false,
            pushedCount = flushSummary.pushedCount,
            pushFailedCount = flushSummary.pushFailedCount,
            addedCount = mergeCounts.first,
            removedCount = mergeCounts.second,
            isAuthoritativePull = serverResult.isAuthoritative,
            errorMessage = serverResult.errorMessage
        )
    }

    fun reconcileServerFavoriteFlag(
        streamId: Int,
        type: String,
        title: String,
        isServerFavorite: Boolean,
        posterUrl: String? = null,
        backdropUrl: String? = null,
        streamUrl: String? = null
    ): Boolean {
        if (com.frank.cleantvplayer.util.FallbackPreferences.isLocalFavoritesCacheEnabled(appContext)) {
            return false
        }
        if (streamId <= 0) return false
        val upperType = type.uppercase()
        val id = streamId.toString()
        val changed = synchronized(this) {
            if (pendingOpsMap.containsKey(pendingOpKey(upperType, streamId))) {
                return@synchronized false
            }
            if (isServerFavorite && !favoritesMap.containsKey(id)) {
                if (isRecentlyRemoved(upperType, id)) {
                    return@synchronized false
                }
                favoritesMap[id] = FavoriteRecord(
                    id = id,
                    title = title.ifBlank { "Channel $streamId" },
                    type = upperType,
                    streamId = streamId,
                    posterUrl = posterUrl,
                    backdropUrl = backdropUrl ?: posterUrl,
                    streamUrl = streamUrl,
                    addedTimestamp = System.currentTimeMillis()
                )
                persistToFile()
                true
            } else if (!isServerFavorite && favoritesMap.containsKey(id)) {
                val existing = favoritesMap[id]
                if (existing != null && (existing.streamId ?: 0) > 0) {
                    favoritesMap.remove(id)
                    persistToFile()
                    true
                } else {
                    false
                }
            } else {
                false
            }
        }
        if (changed) notifyListeners()
        return changed
    }

    companion object {
        @Volatile
        private var instance: FavoritesRepository? = null

        fun pendingOpKey(type: String, streamId: Int): String = "${type.uppercase()}:$streamId"

        fun coalescePendingOp(map: MutableMap<String, PendingFavoriteOp>, op: PendingFavoriteOp) {
            if (op.streamId <= 0) return
            map[pendingOpKey(op.type, op.streamId)] = op
        }

        fun reconcileFavorites(
            favoritesMap: MutableMap<String, FavoriteRecord>,
            pendingOps: Collection<PendingFavoriteOp>,
            serverResult: ServerFavoritesResult,
            loadedChannels: List<Channel> = emptyList(),
            homeCategories: List<MediaCategory> = emptyList(),
            isTombstoned: (String, String) -> Boolean = { _, _ -> false }
        ): Pair<Int, Int> {
            val channelsById = loadedChannels.associateBy { it.streamId }
            val pendingAdds = pendingOps.filter { it.action == 1 }.map { it.id }.toSet()
            val pendingRemoves = pendingOps.filter { it.action == 2 }.map { it.id }.toSet()

            val serverEntries = LinkedHashMap<String, ServerFavoriteEntry>()
            serverResult.entries.forEach { entry ->
                if (entry.streamId > 0) {
                    serverEntries[entry.id] = entry
                }
            }
            loadedChannels.filter { it.isFavorite == true && it.streamId > 0 }.forEach { ch ->
                serverEntries.putIfAbsent(
                    ch.id,
                    ServerFavoriteEntry(
                        id = ch.id,
                        streamId = ch.streamId,
                        type = "LIVE",
                        title = ch.name,
                        posterUrl = ch.logoUrl,
                        backdropUrl = ch.logoUrl,
                        streamUrl = ch.streamUrl
                    )
                )
            }
            // Step 4: Do NOT auto-insert non-LIVE homeCategories items whose header contains "favorite".
            // Only explicit server favorite entries and Live TV isFavorite==true flags are reconciled.

            var added = 0
            var removed = 0

            // Add server-favorited items missing locally (unless pending local removal or tombstoned)
            for ((id, entry) in serverEntries) {
                if (id in pendingRemoves) continue
                if (isTombstoned(entry.type, id)) continue
                val channelMatch = if (entry.type.equals("LIVE", ignoreCase = true)) channelsById[entry.streamId] else null
                val existing = favoritesMap[id]
                if (existing == null) {
                    val resolvedTitle = channelMatch?.name ?: entry.title?.takeIf { it.isNotBlank() } ?: "Favorite ${entry.streamId}"
                    val resolvedPoster = channelMatch?.logoUrl ?: entry.posterUrl
                    val resolvedStreamUrl = channelMatch?.streamUrl ?: entry.streamUrl
                    favoritesMap[id] = FavoriteRecord(
                        id = id,
                        title = resolvedTitle,
                        type = entry.type.uppercase(),
                        streamId = entry.streamId,
                        posterUrl = resolvedPoster,
                        backdropUrl = entry.backdropUrl ?: resolvedPoster,
                        streamUrl = resolvedStreamUrl,
                        addedTimestamp = System.currentTimeMillis()
                    )
                    added++
                } else if (channelMatch != null && (existing.streamUrl.isNullOrBlank() || existing.posterUrl.isNullOrBlank())) {
                    favoritesMap[id] = existing.copy(
                        title = channelMatch.name.ifBlank { existing.title },
                        posterUrl = existing.posterUrl ?: channelMatch.logoUrl,
                        backdropUrl = existing.backdropUrl ?: channelMatch.logoUrl,
                        streamUrl = existing.streamUrl ?: channelMatch.streamUrl
                    )
                }
            }

            // Only prune local provider favorites absent from server when pull is authoritative
            if (serverResult.isAuthoritative) {
                val serverIds = serverEntries.keys
                val toRemove = favoritesMap.values.filter { rec ->
                    val sid = rec.streamId
                    sid != null && sid > 0 && rec.id !in serverIds && rec.id !in pendingAdds
                }.map { it.id }

                toRemove.forEach { id ->
                    if (favoritesMap.remove(id) != null) {
                        removed++
                    }
                }
            }

            return added to removed
        }

        fun canonicalLiveComparator(): Comparator<FavoriteRecord> =
            compareByDescending<FavoriteRecord> { it.pinned }
                .thenBy { it.sortOrder ?: Int.MAX_VALUE }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.title.trim() }
                .thenBy { it.id }

        fun filterAndSortLiveRecords(records: Collection<FavoriteRecord>): List<FavoriteRecord> {
            return records
                .filter { it.type.equals("LIVE", ignoreCase = true) }
                .sortedWith(canonicalLiveComparator())
        }

        fun filterAndSortLiveChannels(records: Collection<FavoriteRecord>): List<Channel> {
            return filterAndSortLiveRecords(records).map { rec ->
                val sid = rec.streamId ?: rec.id.toIntOrNull() ?: rec.id.hashCode()
                Channel(
                    streamId = sid,
                    name = rec.title,
                    logoUrl = rec.posterUrl,
                    streamUrl = rec.streamUrl
                )
            }
        }

        fun getInstance(context: Context): FavoritesRepository {
            return instance ?: synchronized(this) {
                instance ?: FavoritesRepository(context).also { instance = it }
            }
        }
    }
}
