package com.nuvio.app.features.yamtrack

import co.touchlab.kermit.Logger
import com.nuvio.app.features.tracking.TRACKING_COMPLETION_BAR_PERCENT
import com.nuvio.app.features.tracking.TrackingHistoryItem
import com.nuvio.app.features.tracking.TrackingHistoryWriter
import com.nuvio.app.features.tracking.TrackingMediaReference
import com.nuvio.app.features.tracking.TrackingMutationResult
import com.nuvio.app.features.tracking.TrackingProviderId
import com.nuvio.app.features.tracking.TrackingScrobbleAction
import com.nuvio.app.features.tracking.TrackingScrobbleEvent
import com.nuvio.app.features.tracking.TrackingScrobbler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * Sends watches to Yamtrack.
 *
 * Yamtrack has no "watching now" state, so of the player's scrobbles only a stop past the
 * completion point matters: it records the movie or episode as watched. Marks made by hand in
 * Nuvio arrive through the history writer (see [YamtrackWatchedSyncAdapter]).
 */
class YamtrackTrackingWrites internal constructor(
    private val store: YamtrackAuthStore,
    private val api: YamtrackApiClient,
) : TrackingScrobbler, TrackingHistoryWriter {
    override val providerId = TrackingProviderId.YAMTRACK
    private val log = Logger.withTag("Yamtrack")
    private val writeLock = Mutex()

    override suspend fun scrobble(profileId: Int, action: TrackingScrobbleAction, event: TrackingScrobbleEvent) {
        if (action != TrackingScrobbleAction.STOP) return
        val percent = event.progressPercent.coerceIn(0.0, 100.0)
        val reachedCredits = event.contentEndPercent?.let { percent >= it } == true
        if (percent < TRACKING_COMPLETION_BAR_PERCENT && !reachedCredits) return
        val scope = scope(profileId)
        val target = YamtrackTargets.resolve(event.media)
        if (target == null) {
            note(scope, event.media.title ?: "Unknown title", ok = false, message = "No ID Yamtrack understands")
            return
        }
        // The same playback can end more than once (stop, resume, stop): one watch per playback.
        val idempotencyKey = event.playbackId.takeIf { it != 0L }?.let { "nuvio:$it:${target.key}" }
        send(scope, target, "watched", watchedAtIso = null, idempotencyKey = idempotencyKey)
    }

    override suspend fun addToHistory(profileId: Int, items: Collection<TrackingHistoryItem>): TrackingMutationResult {
        val scope = scope(profileId)
        var notFound = 0
        writeLock.withLock {
            items.forEach { item ->
                val target = YamtrackTargets.resolve(item.media)
                if (target == null || !send(scope, target, "watched", item.watchedAtEpochMs?.let(::iso), null)) {
                    notFound += 1
                }
            }
        }
        return TrackingMutationResult(attemptedCount = items.size, notFoundCount = notFound)
    }

    override suspend fun removeFromHistory(
        profileId: Int,
        items: Collection<TrackingMediaReference>,
    ): TrackingMutationResult {
        val scope = scope(profileId)
        var notFound = 0
        writeLock.withLock {
            items.forEach { media ->
                val target = YamtrackTargets.resolve(media)
                if (target == null || !send(scope, target, "unwatched", null, null)) notFound += 1
            }
        }
        return TrackingMutationResult(attemptedCount = items.size, notFoundCount = notFound)
    }

    /** Returns false when Yamtrack could not match the item; throws on connection or auth failures. */
    private suspend fun send(
        scope: YamtrackAuthScope,
        target: YamtrackTarget,
        action: String,
        watchedAtIso: String?,
        idempotencyKey: String?,
    ): Boolean {
        val response = try {
            api.postExt(scope, "scrobble", target.toJson(action, watchedAtIso, idempotencyKey))
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            note(scope, target.label, ok = false, message = (error as? YamtrackApiException)?.message ?: "Could not reach Yamtrack")
            throw error
        }
        if (response.status !in 200..299) {
            val message = response.errorMessage() ?: "Yamtrack could not match this item"
            log.w { "Yamtrack $action ${target.key} -> ${response.status}: $message" }
            note(scope, target.label, ok = false, message = message)
            return false
        }
        val result = response.string("result")
        if (action == "watched") {
            note(scope, target.label, ok = true, message = if (result == "duplicate") "Already recorded" else null)
        }
        return true
    }

    private fun note(scope: YamtrackAuthScope, title: String, ok: Boolean, message: String?) {
        store.recordActivity(YamtrackActivity(title, ok, Clock.System.now().toEpochMilliseconds(), message), scope)
    }

    private fun scope(profileId: Int): YamtrackAuthScope = store.scope().also {
        if (it.profileId != profileId) throw CancellationException("Yamtrack profile changed")
    }

    private fun iso(epochMs: Long): String = Instant.fromEpochMilliseconds(epochMs).toString()
}
