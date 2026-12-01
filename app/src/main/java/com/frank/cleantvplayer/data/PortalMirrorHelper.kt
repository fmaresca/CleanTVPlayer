package com.frank.cleantvplayer.data

object PortalMirrorHelper {
    private val PORTAL_ROW_ORDER = listOf(
        "noteworthy",
        "continue watching",
        "my favorites",
        "critically acclaimed",
        "most popular",
        "new movie arrivals",
        "recently added movies",
        "recent episodes"
    )

    private val VIEW_ALL_ROWS = setOf(
        "most popular",
        "new movie arrivals",
        "recently added movies",
        "recent episodes"
    )

    fun orderPortalCategories(categories: List<MediaCategory>): List<MediaCategory> {
        if (categories.size <= 1) return categories
        return categories.sortedBy { cat ->
            val key = cat.header.trim().lowercase()
            val idx = PORTAL_ROW_ORDER.indexOfFirst { key == it || key.contains(it) }
            if (idx >= 0) idx else PORTAL_ROW_ORDER.size
        }
    }

    fun shouldShowViewAll(header: String): Boolean {
        val key = header.trim().lowercase()
        return VIEW_ALL_ROWS.any { key == it || key.contains(it) }
    }
}
