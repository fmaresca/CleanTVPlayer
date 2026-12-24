package com.frank.cleantvplayer.data

import com.google.gson.JsonDeserializationContext
import com.google.gson.JsonDeserializer
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.lang.reflect.Type
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Step 2 & Step 3 (vc105): Strict body classification & tolerant EPG timestamp/response normalizer.
 * - Classifies HTTP 200 bodies (ARRAY / WRAPPER_DATA / WRAPPER_EMPTY / ERROR_OBJECT / HTML / EMPTY).
 * - Naive timestamps default to DEVICE timezone (NOT UTC, fixing Central 6h shift).
 * - Explicit zone/offset always wins; invalid zone ID falls back to device TZ.
 * - Merges ALL programme arrays on a channel; prefers program_title / title over name.
 */
object EpgTimestampNormalizer {

    enum class BodyClass {
        ARRAY,
        WRAPPER_DATA,
        WRAPPER_EMPTY,
        ERROR_OBJECT,
        HTML,
        EMPTY
    }

    data class ParseStats(
        val bodyClass: BodyClass = BodyClass.EMPTY,
        val topLevelKeys: List<String> = emptyList(),
        val droppedUnparseable: Int = 0
    )

    private val START_KEYS = arrayOf("startEpochMs", "start", "start_epoch", "start_timestamp", "start_time", "startTime", "timestart")
    private val END_KEYS = arrayOf("endEpochMs", "end", "stop", "end_epoch", "stop_timestamp", "end_time", "endTime", "timeend")
    private val TITLE_KEYS = arrayOf("title", "program_title", "name")
    private val DESC_KEYS = arrayOf("plot", "overview", "description", "desc", "synopsis", "summary", "details", "long_description", "short_description")
    private val ID_KEYS = arrayOf("id", "program_id", "epg_id")
    private val PROGRAM_ARRAY_KEYS = arrayOf("schedule", "schedules", "programs", "epg", "listings")
    private val CHANNEL_ARRAY_KEYS = arrayOf("channels", "results", "data", "epg", "listings", "response", "result")
    private val ERROR_KEYS = setOf("error", "err", "message", "status_message", "detail")

    fun classifyBody(raw: String?): BodyClass {
        val clean = raw?.trim()?.trimStart('\uFEFF').orEmpty()
        if (clean.isEmpty() || clean == "null") return BodyClass.EMPTY
        val lowerStart = clean.take(40).lowercase()
        if (lowerStart.startsWith("<!doctype") || lowerStart.startsWith("<html") || lowerStart.startsWith("<?xml")) {
            return BodyClass.HTML
        }
        return try {
            val root = JsonParser.parseString(clean)
            when {
                root.isJsonArray -> if (root.asJsonArray.size() > 0) BodyClass.ARRAY else BodyClass.WRAPPER_EMPTY
                root.isJsonObject -> {
                    val obj = root.asJsonObject
                    val arrKey = CHANNEL_ARRAY_KEYS.firstOrNull { obj.has(it) && obj.get(it).isJsonArray }
                    if (arrKey != null) {
                        if (obj.getAsJsonArray(arrKey).size() > 0) BodyClass.WRAPPER_DATA else BodyClass.WRAPPER_EMPTY
                    } else if (obj.keySet().any { it.lowercase() in ERROR_KEYS }) {
                        BodyClass.ERROR_OBJECT
                    } else {
                        BodyClass.WRAPPER_EMPTY
                    }
                }
                else -> BodyClass.EMPTY
            }
        } catch (_: Exception) {
            BodyClass.EMPTY
        }
    }

    private fun resolveTimeZone(tzHint: String?): TimeZone {
        val clean = tzHint?.trim().orEmpty()
        if (clean.isEmpty() || clean.equals("null", true)) return TimeZone.getDefault()
        val parsed = TimeZone.getTimeZone(clean)
        return if (parsed.id == "GMT" && !clean.equals("GMT", true) && !clean.equals("UTC", true) && !clean.startsWith("GMT", true)) {
            TimeZone.getDefault()
        } else {
            parsed
        }
    }

    fun parseEpochMs(raw: String?, tzHint: String? = null): Long {
        val clean = raw?.trim().orEmpty()
        if (clean.isEmpty() || clean.equals("null", true)) return 0L
        clean.toLongOrNull()?.let { n ->
            return when {
                n <= 0L -> 0L
                n in 1_000_000_000L..99_999_999_999L -> n * 1000L
                else -> n
            }
        }
        clean.toDoubleOrNull()?.let { d ->
            val n = d.toLong()
            if (n > 0L) {
                return if (n in 1_000_000_000L..99_999_999_999L) n * 1000L else n
            }
        }

        // Step 3.2 (vc105): Naive timestamps default to DEVICE timezone (fixes 6h Central shift).
        val naiveTz = resolveTimeZone(tzHint)
        val patterns = listOf(
            "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
            "yyyy-MM-dd'T'HH:mm:ssXXX",
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
            "yyyy-MM-dd'T'HH:mm:ss.SSS",
            "yyyy-MM-dd'T'HH:mm:ss",
            "yyyy-MM-dd HH:mm:ss.SSS",
            "yyyy-MM-dd HH:mm:ss",
            "yyyy-MM-dd HH:mm",
            "yyyyMMddHHmmss Z",
            "yyyyMMddHHmmss"
        )
        for (p in patterns) {
            val parsed = runCatching {
                SimpleDateFormat(p, Locale.US).apply {
                    isLenient = true
                    if (!p.contains('Z') && !p.contains('X')) timeZone = naiveTz
                }.parse(clean)?.time
            }.getOrNull()
            if (parsed != null && parsed > 0L) return parsed
        }
        return 0L
    }

    fun parseEpochMs(el: JsonElement?, tzHint: String? = null): Long {
        if (el == null || el.isJsonNull) return 0L
        return if (el.isJsonPrimitive) {
            val prim = el.asJsonPrimitive
            if (prim.isNumber) {
                val n = prim.asLong
                when {
                    n <= 0L -> 0L
                    n in 1_000_000_000L..99_999_999_999L -> n * 1000L
                    else -> n
                }
            } else {
                parseEpochMs(prim.asString, tzHint)
            }
        } else 0L
    }

    private fun readString(obj: JsonObject, vararg keys: String): String? {
        for (k in keys) {
            val el = obj.get(k) ?: continue
            if (el.isJsonNull) continue
            if (el.isJsonPrimitive) {
                val s = el.asString.trim()
                if (s.isNotEmpty() && !s.equals("null", true)) return s
            }
        }
        return null
    }

    private fun readElement(obj: JsonObject, vararg keys: String): JsonElement? {
        for (k in keys) {
            val el = obj.get(k)
            if (el != null && !el.isJsonNull) return el
        }
        return null
    }

    fun parseProgramObject(obj: JsonObject): EpgProgram? {
        val title = readString(obj, *TITLE_KEYS) ?: return null
        val tzHint = readString(obj, "timezone")
        val startMs = parseEpochMs(readElement(obj, *START_KEYS), tzHint)
        val endMs = parseEpochMs(readElement(obj, *END_KEYS), tzHint)
        val id = readString(obj, *ID_KEYS).orEmpty()
        val desc = readString(obj, *DESC_KEYS)
        return EpgProgram(
            id = id,
            title = title,
            description = desc,
            startEpochMs = startMs,
            endEpochMs = endMs
        )
    }

    fun parseChannelObjectWithStats(obj: JsonObject): Pair<Channel, Int> {
        val streamId = readString(obj, "stream_id", "streamId", "code", "id")?.toIntOrNull() ?: 0
        val name = readString(obj, "name", "title").orEmpty()
        val logoUrl = readString(obj, "stream_icon", "logoUrl", "logo", "icon")
        val streamType = readString(obj, "stream_type", "type", "category", "category_name", "group", "region")
        val tags = readString(obj, "tags")
        val channelId = readString(obj, "channel_id", "channelId", "callsign")
        val streamUrl = readString(obj, "live_url", "streamUrl", "url")
        val tvArchive = readString(obj, "tv_archive")?.toIntOrNull() ?: 0
        val tvArchiveDur = readString(obj, "tv_archive_duration")?.toIntOrNull() ?: 0
        val isFavRaw = readElement(obj, "is_favorite", "isFavorite", "favorite", "fav")
        val isFavorite = when {
            isFavRaw == null || !isFavRaw.isJsonPrimitive -> null
            isFavRaw.asJsonPrimitive.isBoolean -> isFavRaw.asBoolean
            isFavRaw.asJsonPrimitive.isNumber -> isFavRaw.asInt != 0
            else -> isFavRaw.asString.equals("true", true) || isFavRaw.asString == "1"
        }

        val combinedPrograms = mutableListOf<EpgProgram>()
        var dropped = 0
        for (key in PROGRAM_ARRAY_KEYS) {
            val arrEl = obj.get(key) ?: continue
            if (!arrEl.isJsonArray) continue
            for (item in arrEl.asJsonArray) {
                try {
                    if (item.isJsonObject) {
                        val prog = parseProgramObject(item.asJsonObject)
                        if (prog != null) combinedPrograms.add(prog) else dropped++
                    }
                } catch (_: Exception) {
                    dropped++
                }
            }
        }
        val deduped = combinedPrograms
            .distinctBy { prog ->
                val pid = prog.id.trim()
                if (pid.isNotEmpty()) "id:$pid" else "${prog.startEpochMs}|${prog.title.trim().lowercase()}"
            }
            .sortedBy { it.startEpochMs }

        return Channel(
            streamId = streamId,
            name = name,
            logoUrl = logoUrl,
            streamType = streamType,
            tags = tags,
            channelId = channelId,
            streamUrl = streamUrl,
            programs = deduped,
            schedules = emptyList(),
            tv_archive = tvArchive,
            tv_archive_duration = tvArchiveDur,
            isFavorite = isFavorite
        ) to dropped
    }

    fun parseChannelListJson(raw: String?): List<Channel> {
        return parseChannelListWithStats(raw).first
    }

    fun parseChannelListWithStats(raw: String?): Pair<List<Channel>, ParseStats> {
        val clean = raw?.trim()?.trimStart('\uFEFF').orEmpty()
        val bodyClass = classifyBody(clean)
        if (bodyClass != BodyClass.ARRAY && bodyClass != BodyClass.WRAPPER_DATA) {
            return emptyList<Channel>() to ParseStats(bodyClass = bodyClass)
        }
        return try {
            val root = JsonParser.parseString(clean)
            val topKeys = if (root.isJsonObject) root.asJsonObject.keySet().toList() else emptyList()
            val array = when {
                root.isJsonArray -> root.asJsonArray
                root.isJsonObject -> {
                    val obj = root.asJsonObject
                    val key = CHANNEL_ARRAY_KEYS.firstOrNull { obj.has(it) && obj.get(it).isJsonArray }
                    if (key != null) obj.getAsJsonArray(key) else return emptyList<Channel>() to ParseStats(bodyClass, topKeys)
                }
                else -> return emptyList<Channel>() to ParseStats(bodyClass, topKeys)
            }
            val list = mutableListOf<Channel>()
            var droppedTotal = 0
            for (el in array) {
                if (el.isJsonObject) {
                    val (ch, dropped) = parseChannelObjectWithStats(el.asJsonObject)
                    list.add(ch)
                    droppedTotal += dropped
                }
            }
            list to ParseStats(bodyClass = bodyClass, topLevelKeys = topKeys, droppedUnparseable = droppedTotal)
        } catch (_: Exception) {
            emptyList<Channel>() to ParseStats(bodyClass = bodyClass)
        }
    }

    val programDeserializer: JsonDeserializer<EpgProgram> =
        JsonDeserializer { json: JsonElement, _: Type, _: JsonDeserializationContext ->
            if (json.isJsonObject) parseProgramObject(json.asJsonObject) ?: EpgProgram()
            else EpgProgram()
        }
}
