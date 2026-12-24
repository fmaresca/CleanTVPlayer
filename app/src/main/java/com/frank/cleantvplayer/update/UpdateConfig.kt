package com.frank.cleantvplayer.update

/**
 * Single source of truth for the public GitHub releases-only repository.
 * ZERO app source code lives in this repo; only release APK assets and update.json.
 */
object UpdateConfig {
    const val OWNER = "fmaresca"
    const val REPO = "daotv-releases"
    const val BRANCH = "main"

    val MANIFEST_URL: String
        get() = "https://raw.githubusercontent.com/$OWNER/$REPO/$BRANCH/update.json"

    val ALLOWED_APK_HOSTS: Set<String> = setOf(
        "github.com",
        "raw.githubusercontent.com",
        "objects.githubusercontent.com",
        "release-assets.githubusercontent.com"
    )

    const val AUTO_CHECK_INTERVAL_MS = 5L * 60L * 1000L       // 5 minutes (vc106: warm resume throttle)
    const val RETRY_AFTER_FAILURE_MS = 2L * 60L * 1000L       // 2 minutes (< AUTO_CHECK_INTERVAL_MS)
    const val MAX_MANIFEST_BYTES = 64L * 1024L                // 64 KB
    const val SIZE_TOLERANCE_BYTES = 1024L * 1024L            // 1 MB
    const val HTTP_TIMEOUT_SECONDS = 10L
    const val EXPECTED_PACKAGE_NAME = "com.frank.cleantvplayer"
    const val UPDATES_CACHE_SUBDIR = "updates"

    fun isPlaceholder(owner: String = OWNER, repo: String = REPO): Boolean =
        owner.startsWith("TODO_", ignoreCase = true) ||
            repo.startsWith("TODO_", ignoreCase = true) ||
            owner.isBlank() ||
            repo.isBlank()
}
