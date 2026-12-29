package com.nuvio.app.features.yamtrack

import com.nuvio.app.features.updater.AppUpdaterRepository
import com.nuvio.app.features.updater.UpdateChannel
import com.nuvio.app.features.updater.VersionUtils
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class YamtrackReleasesTest {
    @Test
    fun installedTagComesFromTheBuildNumber() {
        assertEquals("1.1.0-beta.13-yamtrack.1", YamtrackReleases.installedTag("1.1.0-beta.13", 17101))
        assertEquals("1.1.0-beta.13-yamtrack.12", YamtrackReleases.installedTag("1.1.0-beta.13", 17112))
        assertEquals("1.1.0-beta.13", YamtrackReleases.installedTag("1.1.0-beta.13", 171))
    }

    @Test
    fun theInstalledReleaseIsNotAnUpdate() {
        val installed = YamtrackReleases.installedTag("1.1.0-beta.13", 17101)
        assertFalse(VersionUtils.isRemoteNewer("1.1.0-beta.13-yamtrack.1", installed))
        assertFalse(VersionUtils.isRemoteNewer("1.1.0-beta.12-yamtrack.3", installed))
        assertFalse(VersionUtils.isRemoteNewer("1.1.0-beta.9-yamtrack.2", installed))
    }

    @Test
    fun rebuildsAndLaterVersionsAreUpdates() {
        val installed = YamtrackReleases.installedTag("1.1.0-beta.13", 17102)
        assertTrue(VersionUtils.isRemoteNewer("1.1.0-beta.13-yamtrack.3", installed))
        assertTrue(VersionUtils.isRemoteNewer("1.1.0-beta.13-yamtrack.10", installed))
        assertTrue(VersionUtils.isRemoteNewer("1.1.0-beta.14-yamtrack.1", installed))
        assertTrue(VersionUtils.isRemoteNewer("1.1.0-yamtrack.1", installed))
        assertTrue(VersionUtils.isRemoteNewer("1.1.1-yamtrack.1", "1.1.0-yamtrack.4"))
    }

    @Test
    fun stableForkReleasesAreNotPrereleases() {
        assertFalse(VersionUtils.isPrerelease("1.2.0-yamtrack.1"))
        assertTrue(VersionUtils.isPrerelease("1.2.0-beta.1-yamtrack.1"))
    }

    @Test
    fun theUpdaterPicksTheNewestForkRelease() {
        fun release(tag: String) = """{"tag_name": "$tag", "name": "Nuvio + Yamtrack", "prerelease": true,
            "assets": [{"name": "nuvio-yamtrack.ipa", "browser_download_url": "https://example.com/$tag/nuvio-yamtrack.ipa"}]}"""
        val body = listOf(
            "1.1.0-beta.9-yamtrack.2",
            "1.1.0-beta.13-yamtrack.1",
            "1.1.0-beta.13-yamtrack.2",
            "1.1.0-beta.12-yamtrack.1",
        ).joinToString(",", "[", "]", transform = ::release)
        assertEquals(
            "1.1.0-beta.13-yamtrack.2",
            AppUpdaterRepository.selectUpdate(body, UpdateChannel.BETA, emptyList())?.tag,
        )
    }
}
