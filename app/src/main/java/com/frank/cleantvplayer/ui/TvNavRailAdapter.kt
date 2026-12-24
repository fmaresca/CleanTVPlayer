package com.frank.cleantvplayer.ui

import android.graphics.Color
import android.graphics.Typeface
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.frank.cleantvplayer.R

enum class TvNavActionType {
    BROWSE_CATEGORY,
    MENU_ACTION
}

sealed class TvNavEntry {
    data class SectionHeader(val title: String) : TvNavEntry()
    data class MenuItem(
        val id: String,
        val label: String,
        val icon: String,
        val actionType: TvNavActionType,
        val target: String
    ) : TvNavEntry()
}

object TvNavRailCatalog {
    val browseItems: List<TvNavEntry.MenuItem> = listOf(
        TvNavEntry.MenuItem("search", "Search", "🔍", TvNavActionType.MENU_ACTION, "Search"),
        TvNavEntry.MenuItem("home", "Home", "🏠", TvNavActionType.BROWSE_CATEGORY, "home"),
        TvNavEntry.MenuItem("continue_watching", "Continue Watching", "▶", TvNavActionType.MENU_ACTION, "Continue Watching"),
        TvNavEntry.MenuItem("favorite_live", "Favorite Live TV", "★", TvNavActionType.BROWSE_CATEGORY, "favorite_live"),
        TvNavEntry.MenuItem("favorites", "Favorites", "❤", TvNavActionType.BROWSE_CATEGORY, "favorites"),
        TvNavEntry.MenuItem("new_episodes", "New Episodes", "🆕", TvNavActionType.MENU_ACTION, "New Episodes"),
        TvNavEntry.MenuItem("movies", "Movies", "🎬", TvNavActionType.BROWSE_CATEGORY, "movies"),
        TvNavEntry.MenuItem("series", "Shows & Series", "📺", TvNavActionType.BROWSE_CATEGORY, "series"),
        TvNavEntry.MenuItem("live", "Live Channels", "📡", TvNavActionType.BROWSE_CATEGORY, "live"),
        TvNavEntry.MenuItem("dvr", "DVR Recordings", "📼", TvNavActionType.BROWSE_CATEGORY, "dvr")
    )

    val settingsItems: List<TvNavEntry.MenuItem> = listOf(
        TvNavEntry.MenuItem("check_updates", "Check for Updates", "🔄", TvNavActionType.MENU_ACTION, "Check for Updates"),
        TvNavEntry.MenuItem("epg", "Live TV EPG Guide", "📅", TvNavActionType.MENU_ACTION, "Live TV EPG Guide"),
        TvNavEntry.MenuItem("dvr_scheduler", "DVR Scheduler & Manager", "⏱", TvNavActionType.MENU_ACTION, "DVR Scheduler & Manager"),
        TvNavEntry.MenuItem("manage_continue_watching", "Manage Continue Watching", "⏯", TvNavActionType.MENU_ACTION, "Manage Continue Watching"),
        TvNavEntry.MenuItem("categories", "Browse by Category", "🗂", TvNavActionType.MENU_ACTION, "Browse by Category"),
        TvNavEntry.MenuItem("channel_options", "Channel Options (Sort & Hide)", "🎛", TvNavActionType.MENU_ACTION, "Channel Options (Sort & Hide)"),
        TvNavEntry.MenuItem("import_m3u", "Import channels (M3U)", "📥", TvNavActionType.MENU_ACTION, "Import channels (M3U)"),
        TvNavEntry.MenuItem("account", "Account & Subscription", "👤", TvNavActionType.MENU_ACTION, "Account & Subscription"),
        TvNavEntry.MenuItem("support", "Customer Support", "💬", TvNavActionType.MENU_ACTION, "Customer Support"),
        TvNavEntry.MenuItem("backup_restore", "Backup & Restore Settings", "💾", TvNavActionType.MENU_ACTION, "Backup & Restore Settings"),
        TvNavEntry.MenuItem("clear_cache", "Clear Cache", "🧹", TvNavActionType.MENU_ACTION, "Clear Cache"),
        TvNavEntry.MenuItem("labs", "DaoTV Labs & Fallbacks", "🧪", TvNavActionType.MENU_ACTION, "DaoTV Labs & Fallbacks"),
        TvNavEntry.MenuItem("interface_mode", "Interface Mode (TV / Phone)", "🖥", TvNavActionType.MENU_ACTION, "Interface Mode (TV / Phone)"),
        TvNavEntry.MenuItem("diagnostics", "Backend Diagnostics", "🩺", TvNavActionType.MENU_ACTION, "Backend Diagnostics"),
        TvNavEntry.MenuItem("report_bugs", com.frank.cleantvplayer.util.BugReportHelper.MENU_LABEL, "🐞", TvNavActionType.MENU_ACTION, com.frank.cleantvplayer.util.BugReportHelper.MENU_LABEL),
        TvNavEntry.MenuItem("server_settings", "Server Settings", "🌐", TvNavActionType.MENU_ACTION, "Server Settings"),
        TvNavEntry.MenuItem("logout", "Logout", "🚪", TvNavActionType.MENU_ACTION, "Logout"),
        TvNavEntry.MenuItem("exit", AppExitHelper.MENU_LABEL, "⏻", TvNavActionType.MENU_ACTION, AppExitHelper.MENU_LABEL)
    )

    fun buildEntries(): List<TvNavEntry> = buildList {
        add(TvNavEntry.SectionHeader("Browse & Quick Jump"))
        addAll(browseItems)
        add(TvNavEntry.SectionHeader("Menu & Settings"))
        addAll(settingsItems)
    }
}

class TvNavRailAdapter(
    private val entries: List<TvNavEntry> = TvNavRailCatalog.buildEntries(),
    private val onItemClicked: (TvNavEntry.MenuItem) -> Unit,
    private val onItemFocused: (Int, TvNavEntry.MenuItem) -> Unit,
    private val onMoveFocusRight: () -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    companion object {
        private const val VIEW_TYPE_HEADER = 0
        private const val VIEW_TYPE_ITEM = 1
    }

    private var activeItemId: String = "home"

    fun setActiveItemId(id: String) {
        if (activeItemId == id) return
        val oldIndex = entries.indexOfFirst { it is TvNavEntry.MenuItem && it.id == activeItemId }
        val newIndex = entries.indexOfFirst { it is TvNavEntry.MenuItem && it.id == id }
        activeItemId = id
        if (oldIndex >= 0) notifyItemChanged(oldIndex)
        if (newIndex >= 0) notifyItemChanged(newIndex)
    }

    fun findFirstFocusablePosition(): Int {
        return entries.indexOfFirst { it is TvNavEntry.MenuItem }.coerceAtLeast(0)
    }

    fun findLastFocusablePosition(): Int {
        return entries.indexOfLast { it is TvNavEntry.MenuItem }.coerceAtLeast(0)
    }

    override fun getItemViewType(position: Int): Int {
        return when (entries[position]) {
            is TvNavEntry.SectionHeader -> VIEW_TYPE_HEADER
            is TvNavEntry.MenuItem -> VIEW_TYPE_ITEM
        }
    }

    override fun getItemCount(): Int = entries.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == VIEW_TYPE_HEADER) {
            val view = inflater.inflate(R.layout.item_tv_nav_header, parent, false)
            HeaderViewHolder(view)
        } else {
            val view = inflater.inflate(R.layout.item_tv_nav_menu, parent, false)
            MenuItemViewHolder(view)
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val entry = entries[position]) {
            is TvNavEntry.SectionHeader -> (holder as HeaderViewHolder).bind(entry)
            is TvNavEntry.MenuItem -> (holder as MenuItemViewHolder).bind(entry)
        }
    }

    inner class HeaderViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val titleView: TextView = itemView.findViewById(R.id.tvNavSectionHeader)

        fun bind(header: TvNavEntry.SectionHeader) {
            titleView.text = header.title
        }
    }

    inner class MenuItemViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val indicator: View = itemView.findViewById(R.id.tvNavFocusIndicator)
        private val iconView: TextView = itemView.findViewById(R.id.tvNavItemIcon)
        private val labelView: TextView = itemView.findViewById(R.id.tvNavItemLabel)

        fun bind(item: TvNavEntry.MenuItem) {
            iconView.text = item.icon
            labelView.text = item.label

            val isActive = item.id == activeItemId
            applyVisualState(itemView.hasFocus(), isActive)

            itemView.setOnFocusChangeListener { _, hasFocus ->
                applyVisualState(hasFocus, item.id == activeItemId)
                if (hasFocus) {
                    val pos = bindingAdapterPosition
                    if (pos != RecyclerView.NO_POSITION) {
                        onItemFocused(pos, item)
                    }
                }
            }

            itemView.setOnClickListener {
                setActiveItemId(item.id)
                onItemClicked(item)
            }

            itemView.setOnKeyListener { _, keyCode, event ->
                if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                val pos = bindingAdapterPosition
                when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        onMoveFocusRight()
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_UP -> {
                        // Keep vertical focus contained inside the rail at the top item
                        pos == findFirstFocusablePosition()
                    }
                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        // Keep vertical focus contained inside the rail at the bottom item
                        pos == findLastFocusablePosition()
                    }
                    else -> false
                }
            }
        }

        private fun applyVisualState(hasFocus: Boolean, isActive: Boolean) {
            val ctx = itemView.context
            val gold = ContextCompat.getColor(ctx, R.color.accent_gold)
            val white = ContextCompat.getColor(ctx, R.color.text_white)
            val muted = ContextCompat.getColor(ctx, R.color.text_muted)

            when {
                hasFocus -> {
                    indicator.visibility = View.VISIBLE
                    indicator.setBackgroundColor(gold)
                    itemView.setBackgroundColor(Color.parseColor("#2EE9BE4F"))
                    iconView.setTextColor(gold)
                    labelView.setTextColor(white)
                    labelView.setTypeface(null, Typeface.BOLD)
                }
                isActive -> {
                    indicator.visibility = View.VISIBLE
                    indicator.setBackgroundColor(Color.parseColor("#80E9BE4F"))
                    itemView.setBackgroundColor(Color.parseColor("#18FFFFFF"))
                    iconView.setTextColor(gold)
                    labelView.setTextColor(white)
                    labelView.setTypeface(null, Typeface.BOLD)
                }
                else -> {
                    indicator.visibility = View.INVISIBLE
                    itemView.setBackgroundColor(Color.TRANSPARENT)
                    iconView.setTextColor(muted)
                    labelView.setTextColor(muted)
                    labelView.setTypeface(null, Typeface.NORMAL)
                }
            }
        }
    }
}
