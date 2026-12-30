package com.frank.cleantvplayer.data

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.widget.Toast
import com.frank.cleantvplayer.ui.PlaybackActivity

/**
 * Pure-Kotlin Live Sports Now filter + Sports Mode preference over cached EPG groups.
 * Zero extra network fetches.
 */
object LiveSportsHelper {
    private const val PREFS = "daotv_sports_mode"
    private const val KEY_ENABLED = "sports_mode_enabled"

    private val SPORTS_KEYWORDS = listOf(
        "sport", "espn", "nfl", "nba", "mlb", "nhl", "ufc", "mma", "boxing",
        "soccer", "football", "tennis", "golf", "formula", "f1 ", "motogp",
        "bein", "dazn", "tsn", "premier league", "champions league", "cricket", "rugby"
    )

    fun isSportsModeEnabled(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_ENABLED, false)

    fun setSportsModeEnabled(context: Context, enabled: Boolean) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_ENABLED, enabled).apply()
    }

    fun isSportsGroupTitle(groupTitle: String?): Boolean {
        val g = groupTitle?.trim()?.lowercase().orEmpty()
        if (g.isEmpty()) return false
        return SPORTS_KEYWORDS.any { g.contains(it) }
    }

    fun isSportsChannel(channel: Channel, groupTitle: String? = null): Boolean {
        if (isSportsGroupTitle(groupTitle) || isSportsGroupTitle(channel.streamType)) return true
        val n = channel.name.trim().lowercase()
        return SPORTS_KEYWORDS.any { n.contains(it) }
    }

    /** Returns currently airing sports channels from cached EPG groups (zero network fetch). */
    fun getLiveSportsNow(
        groups: List<EpgGroup>,
        nowMs: Long = System.currentTimeMillis()
    ): List<Pair<Channel, EpgProgram?>> {
        val seen = HashSet<String>()
        val result = ArrayList<Pair<Channel, EpgProgram?>>()
        for (group in groups) {
            val groupIsSports = isSportsGroupTitle(group.title)
            for (ch in group.channels) {
                if (!groupIsSports && !isSportsChannel(ch, group.title)) continue
                val key = if (ch.streamId > 0) "id:${ch.streamId}" else ch.name.lowercase()
                if (!seen.add(key)) continue
                val cur = EpgSanitizer.currentProgram(ch, nowMs)
                result.add(ch to cur)
            }
        }
        return result.sortedWith(
            compareByDescending<Pair<Channel, EpgProgram?>> { it.second != null }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.first.name.trim() }
        )
    }

    fun showLiveSportsDialog(activity: Activity) {
        val enabled = isSportsModeEnabled(activity)
        val liveSports = getLiveSportsNow(EpgCategoryHelper.getCachedGroups())
        val items = mutableListOf<String>()
        items.add("Sports Mode Filter: ${if (enabled) "ON" else "OFF"} (tap to toggle)")
        for ((ch, prog) in liveSports.take(40)) {
            val progLine = if (prog != null) {
                val rem = JumpBackInStore.formatRemaining(prog.endEpochMs, System.currentTimeMillis())
                "${prog.title} ($rem)"
            } else {
                "Live Channel"
            }
            items.add("${ch.name} — $progLine")
        }
        if (liveSports.isEmpty()) {
            items.add("No cached sports channels yet — open Live TV Guide first.")
        }

        AlertDialog.Builder(activity)
            .setTitle("Live Sports Now (${liveSports.size})")
            .setItems(items.toTypedArray()) { _, which ->
                if (which == 0) {
                    setSportsModeEnabled(activity, !enabled)
                    Toast.makeText(
                        activity,
                        "Sports Mode ${if (!enabled) "ON" else "OFF"}",
                        Toast.LENGTH_SHORT
                    ).show()
                    showLiveSportsDialog(activity)
                } else {
                    val picked = liveSports.getOrNull(which - 1)?.first ?: return@setItems
                    activity.startActivity(Intent(activity, PlaybackActivity::class.java).apply {
                        putExtra(PlaybackActivity.EXTRA_TITLE, picked.name)
                        putExtra(PlaybackActivity.EXTRA_STREAM_ID, picked.streamId)
                        putExtra(PlaybackActivity.EXTRA_STREAM_URL, picked.streamUrl)
                        putExtra(PlaybackActivity.EXTRA_IS_LIVE, true)
                        putExtra(PlaybackActivity.EXTRA_MEDIA_TYPE, "LIVE")
                    })
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }
}
