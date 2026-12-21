package com.nuvio.app.features.yamtrack

import com.nuvio.app.features.tracking.TrackingHistoryItem
import com.nuvio.app.features.tracking.TrackingProviderId
import com.nuvio.app.features.tracking.TrackingWatchedProvider
import com.nuvio.app.features.tracking.buildTrackingMediaReference
import com.nuvio.app.features.watched.WatchedItem

/**
 * Mirrors Nuvio's own watched marks to Yamtrack.
 *
 * Nuvio hands marks made by hand ("Mark as watched", "Mark season watched"…) to every connected
 * watched provider. Yamtrack is a write-only destination here: it cannot be chosen as the source
 * of Nuvio's watched state, so [pull] has nothing to return.
 */
class YamtrackWatchedSyncAdapter internal constructor(
    private val writes: YamtrackTrackingWrites,
) : TrackingWatchedProvider {
    override val providerId = TrackingProviderId.YAMTRACK

    override suspend fun pull(profileId: Int, pageSize: Int): List<WatchedItem> = emptyList()

    override suspend fun push(profileId: Int, items: Collection<WatchedItem>) {
        // A whole-series mark has no episode; Nuvio also sends the episodes it covers.
        val pushable = items.filterNot(WatchedItem::isWholeSeriesMark)
        if (pushable.isEmpty()) return
        writes.addToHistory(profileId, pushable.map { TrackingHistoryItem(it.reference(), it.markedAtEpochMs) })
    }

    override suspend fun delete(profileId: Int, items: Collection<WatchedItem>) {
        val removable = items.filterNot(WatchedItem::isWholeSeriesMark)
        if (removable.isEmpty()) return
        writes.removeFromHistory(profileId, removable.map { it.reference() })
    }

    private fun WatchedItem.reference() = buildTrackingMediaReference(
        contentType = type,
        parentMetaId = id,
        videoId = videoId,
        title = name,
        releaseInfo = releaseInfo,
        seasonNumber = season,
        episodeNumber = episode,
    )
}

private fun WatchedItem.isWholeSeriesMark(): Boolean =
    season == null && episode == null && type.trim().lowercase() !in setOf("movie", "film")
