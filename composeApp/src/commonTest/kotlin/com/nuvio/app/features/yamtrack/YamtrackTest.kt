package com.nuvio.app.features.yamtrack

import com.nuvio.app.features.tracking.TrackingHistoryItem
import com.nuvio.app.features.tracking.TrackingScrobbleAction
import com.nuvio.app.features.tracking.TrackingScrobbleEvent
import com.nuvio.app.features.tracking.buildTrackingMediaReference
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

private class MemoryPersistence : YamtrackAuthPersistence {
    val values = mutableMapOf<Int, String>()
    override fun read(profileId: Int): String? = values[profileId]
    override fun write(profileId: Int, value: String?) {
        if (value == null) values.remove(profileId) else values[profileId] = value
    }
    override fun clear() = values.clear()
}

private data class Reply(val status: Int = 200, val body: String = "{}", val contentType: String = "application/json")

private class Server(private val responder: (HttpRequestData) -> Reply) {
    val requests = mutableListOf<HttpRequestData>()
    val client = HttpClient(
        MockEngine { request ->
            requests += request
            val reply = responder(request)
            respond(reply.body, HttpStatusCode.fromValue(reply.status), headersOf(HttpHeaders.ContentType, reply.contentType))
        },
    )
}

private val HttpRequestData.json: JsonObject
    get() = yamtrackJson.parseToJsonElement((body as TextContent).text).jsonObject

private fun JsonObject.str(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull

class YamtrackTest {
    private fun connectedStore(): YamtrackAuthStore {
        val store = YamtrackAuthStore(MemoryPersistence(), 1)
        assertTrue(store.authorize("https://yt.example.com", "tok123", "ahmed", 0L, store.scope()))
        return store
    }

    private fun event(
        contentType: String,
        id: String,
        videoId: String? = null,
        season: Int? = null,
        episode: Int? = null,
        progress: Double,
        contentEnd: Double? = null,
        playbackId: Long = 0L,
    ) = TrackingScrobbleEvent(
        media = buildTrackingMediaReference(contentType, id, videoId, "Title", "2024", season, episode),
        progressPercent = progress,
        contentEndPercent = contentEnd,
        playbackId = playbackId,
    )

    @Test
    fun normalizesServerAddresses() {
        assertEquals("https://yamtrack.example.com", normalizeYamtrackServerUrl(" yamtrack.example.com/ "))
        assertEquals("http://10.0.0.2:8000", normalizeYamtrackServerUrl("http://10.0.0.2:8000/api/ext/v1/"))
        assertEquals("https://h.example.com/yt", normalizeYamtrackServerUrl("https://h.example.com/yt/api/v1"))
        assertEquals("https://h.example.com", normalizeYamtrackServerUrl("https://h.example.com/api"))
        assertNull(normalizeYamtrackServerUrl("ftp://h.example.com"))
        assertNull(normalizeYamtrackServerUrl("   "))
        assertNull(normalizeYamtrackServerUrl("not a host"))
    }

    @Test
    fun resolvesCinemetaMoviesAndEpisodes() = runTest {
        val movie = YamtrackTargets.resolve(buildTrackingMediaReference("movie", "tt0111161", title = "Shawshank"))
        assertNotNull(movie)
        assertTrue(movie.isMovie)
        assertEquals("tt0111161", movie.imdb)
        assertEquals("movie", movie.toJson("watched").str("type"))

        val episode = YamtrackTargets.resolve(
            buildTrackingMediaReference("series", "tt0903747", "tt0903747:2:3", "Breaking Bad", seasonNumber = 2, episodeNumber = 3),
        )
        assertNotNull(episode)
        assertFalse(episode.isMovie)
        assertEquals(2, episode.season)
        assertEquals(3, episode.episode)
        val body = episode.toJson("watched", "2026-12-21T10:00:00Z", "k")
        assertEquals("episode", body.str("type"))
        assertEquals("tt0903747", body["ids"]!!.jsonObject.str("imdb"))
        assertEquals("2026-12-21T10:00:00Z", body.str("watched_at"))
        assertEquals("k", body.str("idempotency_key"))
        assertEquals("Breaking Bad S2E3", episode.label)
    }

    @Test
    fun resolvesTmdbIdsAndAnimeAddonIds() = runTest {
        val tmdb = YamtrackTargets.resolve(buildTrackingMediaReference("series", "tmdb:1396", "tmdb:1396:1:1", seasonNumber = 1, episodeNumber = 1))
        assertEquals(1396L, tmdb?.tmdb)

        // MAL addon: absolute episode numbering straight from the video ID, no TVDB season.
        val mal = YamtrackTargets.resolve(buildTrackingMediaReference("anime", "mal:52991", "mal:52991:7", episodeNumber = 7))
        assertNotNull(mal)
        assertEquals(52991L, mal.mal)
        assertEquals(7, mal.episode)
        assertNull(mal.season)
        assertNull(mal.imdb)

        val anilistMovie = YamtrackTargets.resolve(buildTrackingMediaReference("movie", "anilist:21519"))
        assertNotNull(anilistMovie)
        assertTrue(anilistMovie.isMovie)
        assertEquals(21519L, anilistMovie.anilist)
    }

    @Test
    fun skipsWhatYamtrackCannotMatch() = runTest {
        assertNull(YamtrackTargets.resolve(buildTrackingMediaReference("series", "tt0903747")), "a show without an episode")
        assertNull(YamtrackTargets.resolve(buildTrackingMediaReference("movie", "12345")), "a bare Trakt ID")
    }

    @Test
    fun recordsFinishedPlaybackOnce() = runTest {
        val server = Server { Reply(201, """{"result":"recorded"}""") }
        val store = connectedStore()
        val writes = YamtrackTrackingWrites(store, YamtrackApiClient(store, server.client))

        writes.scrobble(1, TrackingScrobbleAction.START, event("movie", "tt0111161", progress = 0.0))
        writes.scrobble(1, TrackingScrobbleAction.PAUSE, event("movie", "tt0111161", progress = 95.0))
        writes.scrobble(1, TrackingScrobbleAction.STOP, event("movie", "tt0111161", progress = 40.0))
        assertTrue(server.requests.isEmpty(), "only a stop past the completion point is a watch")

        writes.scrobble(1, TrackingScrobbleAction.STOP, event("movie", "tt0111161", progress = 91.0, playbackId = 77L))
        val request = server.requests.single()
        assertEquals("https://yt.example.com/api/ext/v1/scrobble", request.url.toString())
        assertEquals("Bearer tok123", request.headers[HttpHeaders.Authorization])
        assertEquals("watched", request.json.str("action"))
        assertEquals("nuvio:77:movie:tt0111161", request.json.str("idempotency_key"))
        assertEquals(true, store.state.value.lastScrobble?.ok)
    }

    @Test
    fun creditsCountAsFinished() = runTest {
        val server = Server { Reply(201, """{"result":"recorded"}""") }
        val store = connectedStore()
        val writes = YamtrackTrackingWrites(store, YamtrackApiClient(store, server.client))
        writes.scrobble(
            1,
            TrackingScrobbleAction.STOP,
            event("series", "tt0903747", "tt0903747:1:2", 1, 2, progress = 76.0, contentEnd = 75.0),
        )
        assertEquals(1, server.requests.size)
        assertEquals(2, (server.requests.single().json["episode"] as JsonPrimitive).contentOrNull?.toInt())
    }

    @Test
    fun manualMarksAndUnmarks() = runTest {
        val server = Server { request ->
            if (request.json["ids"]!!.jsonObject.str("imdb") == "tt0000404") Reply(404, """{"detail":"No movie matches these IDs."}""")
            else Reply(201, """{"result":"recorded"}""")
        }
        val store = connectedStore()
        val writes = YamtrackTrackingWrites(store, YamtrackApiClient(store, server.client))
        val result = writes.addToHistory(
            1,
            listOf(
                TrackingHistoryItem(buildTrackingMediaReference("movie", "tt0111161"), watchedAtEpochMs = 1_766_311_200_000L),
                TrackingHistoryItem(buildTrackingMediaReference("movie", "tt0000404")),
                TrackingHistoryItem(buildTrackingMediaReference("series", "tt0903747")),
            ),
        )
        assertEquals(3, result.attemptedCount)
        assertEquals(2, result.notFoundCount, "the unmatched movie and the episode-less show")
        assertEquals("2025-12-21T10:00:00Z", server.requests.first().json.str("watched_at"))

        writes.removeFromHistory(1, listOf(buildTrackingMediaReference("movie", "tt0111161")))
        assertEquals("unwatched", server.requests.last().json.str("action"))
    }

    @Test
    fun revokedTokenSignsTheProfileOut() = runTest {
        val server = Server { Reply(401, """{"detail":"Invalid token."}""") }
        val store = connectedStore()
        val writes = YamtrackTrackingWrites(store, YamtrackApiClient(store, server.client))
        try {
            writes.scrobble(1, TrackingScrobbleAction.STOP, event("movie", "tt0111161", progress = 99.0))
            fail("expected the scrobble to fail")
        } catch (error: YamtrackAuthException) {
            assertEquals(YamtrackAuthError.AUTHORIZATION_REVOKED, error.error)
        }
        assertFalse(store.state.value.isAuthenticated)
        assertEquals("https://yt.example.com", store.lastServerUrl(), "the address is kept for reconnecting")
    }

    @Test
    fun recognisesServersThatCannotBeUsed() = runTest {
        val proxy = Server { Reply(200, "<html>Sign in</html>", "text/html") }
        val store = YamtrackAuthStore(MemoryPersistence(), 1)
        assertEquals(YamtrackServerCheck.BLOCKED_BY_PROXY, YamtrackApiClient(store, proxy.client).checkServer("https://yt.example.com"))

        val stock = Server { request ->
            if (request.url.encodedPath.startsWith("/api/v1/")) Reply(200, """{"version":"0.26.0"}""") else Reply(404, """{"detail":"Not found."}""")
        }
        assertEquals(YamtrackServerCheck.NEEDS_FORK, YamtrackApiClient(store, stock.client).checkServer("https://yt.example.com"))

        val fork = Server { Reply(200, """{"service":"yamtrack-ext","ext_version":"1.0.0"}""") }
        assertEquals(YamtrackServerCheck.OK, YamtrackApiClient(store, fork.client).checkServer("https://yt.example.com"))
    }

    @Test
    fun passwordSignInReturnsTheToken() = runTest {
        val server = Server { request ->
            if (request.json.str("password") == "right") Reply(200, """{"token":"abc","username":"ahmed"}""")
            else Reply(401, """{"detail":"Incorrect username or password."}""")
        }
        val api = YamtrackApiClient(YamtrackAuthStore(MemoryPersistence(), 1), server.client)
        assertEquals("abc" to "ahmed", api.exchangePassword("https://yt.example.com", "ahmed", "right"))
        try {
            api.exchangePassword("https://yt.example.com", "ahmed", "wrong")
            fail("expected a sign-in failure")
        } catch (error: YamtrackAuthException) {
            assertEquals(YamtrackAuthError.INVALID_CREDENTIALS, error.error)
        }
    }

    @Test
    fun profilesKeepSeparateAccounts() {
        val persistence = MemoryPersistence()
        val store = YamtrackAuthStore(persistence, 1)
        store.authorize("https://a.example.com", "t1", null, 0L, store.scope())
        store.selectProfile(2)
        assertFalse(store.state.value.isAuthenticated)
        store.selectProfile(1)
        assertEquals("https://a.example.com" to "t1", store.credentials())
    }
}
