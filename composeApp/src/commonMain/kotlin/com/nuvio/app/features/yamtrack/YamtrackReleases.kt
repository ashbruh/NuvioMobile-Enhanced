package com.nuvio.app.features.yamtrack

import com.nuvio.app.core.build.AppVersionConfig

/**
 * This fork's own releases, which the in-app updater follows.
 *
 * They are tagged `<Enhanced tag>-yamtrack.<n>`, for example `1.1.0-beta.13-yamtrack.2`.
 * `yamtrack-follow.yml` sets the app's version name to the Enhanced tag (`1.1.0-beta.13`) and the
 * build number to Enhanced's build number × 100 + n, so n is read back from there.
 */
internal object YamtrackReleases {
    const val REPOSITORY = "ashbruh/NuvioMobile-Enhanced"

    private const val BUILDS_PER_VERSION = 100
    private val tagPattern = Regex("^(.+)-yamtrack\\.(\\d{1,9})$")

    /** Splits a tag into Enhanced's version and this fork's build of it (0 for Enhanced's own). */
    fun split(tag: String): Pair<String, Int> {
        val match = tagPattern.matchEntire(tag) ?: return tag to 0
        return match.groupValues[1] to match.groupValues[2].toInt()
    }

    /** The release tag the running app was published as. */
    fun installedTag(
        versionName: String = AppVersionConfig.VERSION_NAME,
        versionCode: Int = AppVersionConfig.VERSION_CODE,
    ): String {
        // Local builds keep Enhanced's plain build number (3 digits), which carries no n.
        val build = if (versionCode >= 100 * BUILDS_PER_VERSION) versionCode % BUILDS_PER_VERSION else 0
        return if (build == 0) versionName else "$versionName-yamtrack.$build"
    }
}
