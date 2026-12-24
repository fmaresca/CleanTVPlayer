package com.frank.cleantvplayer.data

import android.content.Context
import com.frank.cleantvplayer.util.AtomicFileHelper
import com.google.gson.Gson
import com.google.gson.JsonParser
import com.google.gson.reflect.TypeToken
import java.io.File

/**
 * Step 3 (vc100): Shared category loader with tolerant tag parsing, fallback chain
 * (getTags -> getEpgTags -> derived from getLiveChannels), and 7-day last-good cache.
 */
object CategoryRepository {
    const val CACHE_TTL_MS = 7L * 24L * 60L * 60L * 1000L // 7 days
    private const val CACHE_FILE_NAME = "categories_cache.json"
    private const val FALLBACK_CACHE_FILE_NAME = "categories_fallback_cache.json"
    private val META_TAGS = setOf("ALL", "FAVORITES")
    private val gson = Gson()

    enum class Source {
        TAGS_API,
        EPG_TAGS_API,
        DERIVED_FROM_CHANNELS,
        CACHE,
        EMPTY
    }

    data class LoadResult(
        val tags: List<Tag>,
        val source: Source,
        val lastStatusCode: Int = 0,
        val errorMessage: String? = null,
        val originalSource: Source = source
    ) {
        val isCached: Boolean get() = source == Source.CACHE
        val isVodCapable: Boolean get() = originalSource == Source.TAGS_API
    }

    internal data class CachedCategories(
        val savedAtMs: Long = 0L,
        val tags: List<Tag> = emptyList(),
        val cachedSource: String? = null
    )

    /**
     * Tolerant JSON parser for /4/tag responses:
     * accepts top-level array OR wrapper object's first array under data|tags|categories|result.
     * Maps id|category_id|tag_id and name|category_name|title|tag_name (numbers -> String).
     */
    fun parseTagsJson(raw: String?): List<Tag> {
        val clean = raw?.trim()?.trimStart('\uFEFF').orEmpty()
        if (clean.isEmpty() || clean == "null") return emptyList()
        return try {
            val root = JsonParser.parseString(clean)
            val array = when {
                root.isJsonArray -> root.asJsonArray
                root.isJsonObject -> {
                    val obj = root.asJsonObject
                    val key = listOf("data", "tags", "categories", "result")
                        .firstOrNull { obj.has(it) && obj.get(it).isJsonArray }
                    if (key != null) obj.getAsJsonArray(key) else return emptyList()
                }
                else -> return emptyList()
            }
            val result = mutableListOf<Tag>()
            val seen = HashSet<String>()
            for (el in array) {
                if (!el.isJsonObject) continue
                val o = el.asJsonObject
                fun readStr(vararg keys: String): String {
                    for (k in keys) {
                        val v = o.get(k) ?: continue
                        if (v.isJsonNull) continue
                        if (v.isJsonPrimitive) {
                            val s = v.asString.trim()
                            if (s.isNotEmpty() && !s.equals("null", true)) return s
                        }
                    }
                    return ""
                }
                val id = readStr("id", "category_id", "tag_id")
                val name = readStr("name", "category_name", "title", "tag_name")
                val finalId = id.ifBlank { name }
                val finalName = name.ifBlank { id }
                if (finalId.isBlank() && finalName.isBlank()) continue
                val dedupeKey = "${finalId.lowercase()}|${finalName.lowercase()}"
                if (seen.add(dedupeKey)) {
                    result.add(Tag(id = finalId, name = finalName))
                }
            }
            result
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun deriveFromChannels(channels: List<Channel>, epgTags: List<Tag> = emptyList()): List<Tag> {
        if (channels.isEmpty()) return emptyList()
        val groups = EpgCategoryHelper.groupChannels(channels, epgTags) { false }
        return groups.mapNotNull { g ->
            val title = g.title.trim()
            if (title.isBlank() || title.uppercase() in META_TAGS || title == EpgCategoryHelper.FAVORITES_HEADER) {
                null
            } else {
                Tag(id = title, name = title)
            }
        }
            .distinctBy { it.name.lowercase() }
            .sortedBy { it.name.lowercase() }
    }

    internal fun parseCachedSource(rawSource: String?): Source {
        return when (rawSource?.trim()?.uppercase()) {
            Source.TAGS_API.name -> Source.TAGS_API
            Source.EPG_TAGS_API.name -> Source.EPG_TAGS_API
            Source.DERIVED_FROM_CHANNELS.name -> Source.DERIVED_FROM_CHANNELS
            else -> Source.EMPTY // Legacy vc101 cache without source: treat as non-VOD so it never feeds VOD endpoints
        }
    }

    private fun saveCache(context: Context, tags: List<Tag>, source: Source) {
        if (tags.isEmpty()) return
        runCatching {
            val targetName = if (source == Source.TAGS_API) CACHE_FILE_NAME else FALLBACK_CACHE_FILE_NAME
            val file = File(context.filesDir, targetName)
            val json = gson.toJson(CachedCategories(System.currentTimeMillis(), tags, source.name))
            AtomicFileHelper.writeTextAtomic(file, json)
        }
    }

    private fun loadCacheFile(file: File, nowMs: Long): Pair<List<Tag>, Source>? {
        return runCatching {
            if (!file.exists()) return null
            val cached: CachedCategories = gson.fromJson(
                file.readText(Charsets.UTF_8),
                object : TypeToken<CachedCategories>() {}.type
            ) ?: return null
            if (cached.tags.isEmpty()) return null
            if (cached.savedAtMs <= 0L || (nowMs - cached.savedAtMs) > CACHE_TTL_MS) return null
            cached.tags to parseCachedSource(cached.cachedSource)
        }.getOrNull()
    }

    private fun loadBestCache(context: Context, nowMs: Long = System.currentTimeMillis()): Pair<List<Tag>, Source>? {
        loadCacheFile(File(context.filesDir, CACHE_FILE_NAME), nowMs)?.let { return it }
        return loadCacheFile(File(context.filesDir, FALLBACK_CACHE_FILE_NAME), nowMs)
    }

    fun statusAwareEmptyMessage(result: LoadResult): String {
        return when {
            result.lastStatusCode == 401 || result.lastStatusCode == 403 ->
                "Session expired — sign in again"
            result.lastStatusCode == 404 ->
                "Categories endpoint not found on provider server (404)"
            result.lastStatusCode <= 0 || !result.errorMessage.isNullOrBlank() ->
                "No categories — check connection and retry"
            else ->
                "No categories found on provider server"
        }
    }
}
