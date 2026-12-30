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
import io.ktor.http.HttpMethod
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

private data class Reply(
    val status: Int = 200,
    val body: String = "{}",
    val contentType: String = "application/json",
    val headers: List<Pair<String, String>> = emptyList(),
)

private class Server(private val responder: (HttpRequestData) -> Reply) {
    val requests = mutableListOf<HttpRequestData>()
    val client = HttpClient(
        MockEngine { request ->
            requests += request
            val reply = responder(request)
            val all = (listOf(HttpHeaders.ContentType to reply.contentType) + reply.headers)
                .groupBy({ it.first }, { it.second })
                .map { (name, values) -> name to values }
            respond(reply.body, HttpStatusCode.fromValue(reply.status), headersOf(*all.toTypedArray()))
        },
    )

    val writes get() = requests.filter { it.method != HttpMethod.Get }
}

/** IMDb -> TMDB without the network; no anime mappings unless given. */
private class FakeLookup(
    private val imdb: Map<String, Long> = mapOf("tt0111161" to 278L, "tt0903747" to 1396L),
    private val mappings: YamtrackAnimeMappings? = null,
) : YamtrackIdLookup {
    override suspend fun tmdbFromImdb(imdb: String, isMovie: Boolean): Long? = this.imdb[imdb]
    override suspend fun tmdbFromTvdb(tvdb: String, isMovie: Boolean): Long? = null
    override suspend fun animeMappings(): YamtrackAnimeMappings? = mappings
}

private val HttpRequestData.path: String get() = url.encodedPath

/** A Yamtrack where nothing is tracked yet: details are untracked, writes succeed. */
private fun emptyYamtrack(request: HttpRequestData): Reply = when {
    request.method == HttpMethod.Get && request.path == "/api/v1/media/anime/" ->
        Reply(body = """{"pagination":{"total":0,"limit":1,"offset":0,"next":null},"results":[]}""")
    request.method == HttpMethod.Get -> Reply(body = """{"tracked":false,"max_progress":1,"consumptions":[]}""")
    else -> Reply(201, """{}""")
}

private val HttpRequestData.json: JsonObject
    get() = yamtrackJson.parseToJsonElement((body as TextContent).text).jsonObject

private val HttpRequestData.form: String
    get() = (body as TextContent).text

private fun JsonObject.str(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull

class YamtrackTest {
    private fun connectedStore(): YamtrackAuthStore {
        val store = YamtrackAuthStore(MemoryPersistence(), 1)
        assertTrue(store.authorize("https://yt.example.com", "tok123", "ahmed", 0L, store.scope()))
        return store
    }

    private fun writes(store: YamtrackAuthStore, server: Server, lookup: YamtrackIdLookup = FakeLookup()) =
        YamtrackTrackingWrites(store, YamtrackApiClient(store, server.client), lookup)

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

        val episode = YamtrackTargets.resolve(
            buildTrackingMediaReference("series", "tt0903747", "tt0903747:2:3", "Breaking Bad", seasonNumber = 2, episodeNumber = 3),
        )
        assertNotNull(episode)
        assertFalse(episode.isMovie)
        assertEquals(2, episode.season)
        assertEquals(3, episode.episode)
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
        val server = Server(::emptyYamtrack)
        val store = connectedStore()
        val writes = writes(store, server)

        writes.scrobble(1, TrackingScrobbleAction.START, event("movie", "tt0111161", progress = 0.0))
        writes.scrobble(1, TrackingScrobbleAction.PAUSE, event("movie", "tt0111161", progress = 95.0))
        writes.scrobble(1, TrackingScrobbleAction.STOP, event("movie", "tt0111161", progress = 40.0))
        assertTrue(server.requests.isEmpty(), "only a stop past the completion point is a watch")

        writes.scrobble(1, TrackingScrobbleAction.STOP, event("movie", "tt0111161", progress = 91.0, playbackId = 77L))
        val create = server.writes.single()
        assertEquals("https://yt.example.com/api/v1/media/movie/", create.url.toString())
        assertEquals("Bearer tok123", create.headers[HttpHeaders.Authorization])
        assertEquals("278", create.json.str("media_id"))
        assertEquals("tmdb", create.json.str("source"))
        assertEquals("3", create.json.str("status"))
        assertEquals(true, store.state.value.lastScrobble?.ok)

        // The same playback ending again is not a second watch.
        writes.scrobble(1, TrackingScrobbleAction.STOP, event("movie", "tt0111161", progress = 99.0, playbackId = 77L))
        assertEquals(1, server.writes.size)
    }

    @Test
    fun finishedMovieWatchedAgainIsARewatchUnlessItIsTheSameWatch() = runTest {
        val finishedAt = kotlin.time.Clock.System.now()
        val server = Server { request ->
            when {
                request.method == HttpMethod.Get && request.path == "/api/v1/media/movie/tmdb/278/" -> Reply(
                    body = """{"tracked":true,"consumptions":[{"consumption_id":9,"status":3,"created":"2025-01-01T00:00:00Z","end_date":"$finishedAt"}]}""",
                )
                else -> emptyYamtrack(request)
            }
        }
        val writes = writes(connectedStore(), server)
        writes.scrobble(1, TrackingScrobbleAction.STOP, event("movie", "tt0111161", progress = 99.0))
        assertTrue(server.writes.isEmpty(), "a watch minutes after the last one is the same watch")

        val result = writes.addToHistory(
            1,
            listOf(TrackingHistoryItem(buildTrackingMediaReference("movie", "tt0111161"), watchedAtEpochMs = 1_766_311_200_000L)),
        )
        assertEquals(0, result.notFoundCount)
        assertEquals("/api/v1/media/movie/", server.writes.single().path, "an older date is a rewatch: a new entry")
    }

    @Test
    fun episodesAreRecordedOnTheShow() = runTest {
        val server = Server(::emptyYamtrack)
        val writes = writes(connectedStore(), server)
        writes.scrobble(
            1,
            TrackingScrobbleAction.STOP,
            event("series", "tt0903747", "tt0903747:1:2", 1, 2, progress = 76.0, contentEnd = 75.0),
        )
        val post = server.writes.single()
        assertEquals("/api/v1/media/episode/", post.path)
        assertEquals("1396", post.json.str("media_id"))
        assertEquals("1", post.json.str("season_number"))
        assertEquals("2", post.json.str("episode_number"))
        assertNotNull(post.json.str("end_date"))
    }

    @Test
    fun animeEntriesAdvanceTheirProgress() = runTest {
        val server = Server { request ->
            when {
                request.method == HttpMethod.Get && request.path == "/api/v1/media/anime/mal/52991/" -> Reply(
                    body = """{"tracked":true,"max_progress":28,"consumptions":[{"consumption_id":5,"status":0,"progress":3,"created":"2025-01-01T00:00:00Z"}]}""",
                )
                else -> emptyYamtrack(request)
            }
        }
        val writes = writes(connectedStore(), server)
        writes.scrobble(1, TrackingScrobbleAction.STOP, event("anime", "mal:52991", "mal:52991:7", episode = 7, progress = 95.0))
        val patch = server.writes.single()
        assertEquals(HttpMethod.Patch, patch.method)
        assertEquals("/api/v1/media/anime/mal/52991/history/5/", patch.path)
        assertEquals("7", patch.json.str("progress"))
        assertEquals("1", patch.json.str("status"), "a planned anime starts when an episode is watched")
    }

    @Test
    fun showsTheUserTracksAsAnimeGoToTheAnimeEntry() = runTest {
        val mappings = YamtrackAnimeMappings.parse(
            """{"tmdb_show:1429:s2":{"mal:25777":{"1-12":"1-12"},"anilist:20958":{"1-12":"1-12"},"tvdb_show:267440:s2":{"1-12":"1-12"}}}""",
        )
        val server = Server { request ->
            when {
                request.method == HttpMethod.Get && request.path == "/api/v1/media/anime/" ->
                    Reply(body = """{"pagination":{"total":4},"results":[]}""")
                request.method == HttpMethod.Get && request.path == "/api/v1/media/anime/mal/25777/" -> Reply(
                    body = """{"tracked":true,"max_progress":12,"consumptions":[{"consumption_id":8,"status":1,"progress":1,"created":"2025-01-01T00:00:00Z","start_date":"2025-01-01T00:00:00Z"}]}""",
                )
                else -> emptyYamtrack(request)
            }
        }
        val writes = writes(connectedStore(), server, FakeLookup(mappings = mappings))
        writes.scrobble(1, TrackingScrobbleAction.STOP, event("series", "tmdb:1429", "tmdb:1429:2:3", 2, 3, progress = 99.0))
        val patch = server.writes.single()
        assertEquals("/api/v1/media/anime/mal/25777/history/8/", patch.path)
        assertEquals("3", patch.json.str("progress"))
    }

    @Test
    fun mapsEpisodeRanges() {
        assertEquals(3, YamtrackAnimeMappings.mapEpisodeNumber(mapOf("13-24" to "1-12"), 15))
        assertNull(YamtrackAnimeMappings.mapEpisodeNumber(mapOf("13-24" to "1-12"), 30))
        assertEquals(14, YamtrackAnimeMappings.mapEpisodeNumber(mapOf("1-" to "13-"), 2))
        assertEquals(7, YamtrackAnimeMappings.mapEpisodeNumber(mapOf("1-6" to "1-3,5-7"), 6))
        assertEquals(4, YamtrackAnimeMappings.mapEpisodeNumber(mapOf("1-" to "1-|2"), 2), "two target episodes per source episode")
    }

    @Test
    fun manualMarksAndUnmarks() = runTest {
        val server = Server(::emptyYamtrack)
        val store = connectedStore()
        val writes = writes(store, server, FakeLookup(imdb = mapOf("tt0111161" to 278L)))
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
        assertEquals("2025-12-21T10:00:00Z", server.writes.single().json.str("end_date"))

        val finished = Server { request ->
            if (request.method == HttpMethod.Get && request.path == "/api/v1/media/movie/tmdb/278/") {
                Reply(body = """{"tracked":true,"consumptions":[{"consumption_id":9,"status":3,"created":"2025-01-01T00:00:00Z","end_date":"2025-12-21T10:00:00Z"}]}""")
            } else {
                emptyYamtrack(request)
            }
        }
        writes(store, finished).removeFromHistory(1, listOf(buildTrackingMediaReference("movie", "tt0111161")))
        val undo = finished.writes.single()
        assertEquals(HttpMethod.Patch, undo.method)
        assertEquals("/api/v1/media/movie/tmdb/278/history/9/", undo.path)
        assertEquals("1", undo.json.str("status"))
    }

    @Test
    fun revokedTokenSignsTheProfileOut() = runTest {
        val server = Server { Reply(401, """{"detail":"Invalid token."}""") }
        val store = connectedStore()
        val writes = writes(store, server)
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

        val disabled = Server { Reply(404, """{"detail":"The API is disabled."}""") }
        assertEquals(YamtrackServerCheck.API_DISABLED, YamtrackApiClient(store, disabled.client).checkServer("https://yt.example.com"))

        val other = Server { Reply(404, """{"detail":"Not found."}""") }
        assertEquals(YamtrackServerCheck.NOT_YAMTRACK, YamtrackApiClient(store, other.client).checkServer("https://yt.example.com"))

        val yamtrack = Server { Reply(200, """{"version":"0.27.0","debug":false}""") }
        assertEquals(YamtrackServerCheck.OK, YamtrackApiClient(store, yamtrack.client).checkServer("https://yt.example.com"))
        assertEquals("/api/v1/info/", yamtrack.requests.single().path)
    }

    @Test
    fun passwordSignInReadsTheTokenFromYamtrack() = runTest {
        val loginForm = """<form method="post"><input type="hidden" name="csrfmiddlewaretoken" value="csrf&amp;1"><input name="login"></form>"""
        val integrations = """<input id="token" class="x" type="text" value="tok-abc">"""
        val server = Server { request ->
            val cookie = request.headers["Cookie"].orEmpty()
            when {
                request.path == "/accounts/login/" && request.method == HttpMethod.Get ->
                    Reply(200, loginForm, "text/html", listOf("Set-Cookie" to "csrftoken=c1; Path=/; SameSite=Lax"))
                request.path == "/accounts/login/" ->
                    if ("password=right" in request.form && "csrfmiddlewaretoken=csrf%261" in request.form && "csrftoken=c1" in cookie) {
                        Reply(302, "", "text/html", listOf("Location" to "/", "Set-Cookie" to "sessionid=s1; Path=/; HttpOnly"))
                    } else {
                        Reply(200, loginForm, "text/html")
                    }
                request.path == "/settings/integrations" ->
                    if ("sessionid=s1" in cookie) Reply(200, integrations, "text/html")
                    else Reply(302, "", "text/html", listOf("Location" to "/accounts/login/?next=/settings/integrations"))
                else -> Reply(404)
            }
        }
        val api = YamtrackApiClient(YamtrackAuthStore(MemoryPersistence(), 1), server.client)
        assertEquals("tok-abc" to "ahmed", api.exchangePassword("https://yt.example.com", "ahmed", "right"))
        try {
            api.exchangePassword("https://yt.example.com", "ahmed", "wrong")
            fail("expected a sign-in failure")
        } catch (error: YamtrackAuthException) {
            assertEquals(YamtrackAuthError.INVALID_CREDENTIALS, error.error)
        }
    }

    @Test
    fun passwordSignInBlockedByAProxyIsNotAWrongPassword() = runTest {
        val loginForm = """<input type="hidden" name="csrfmiddlewaretoken" value="c">"""
        val server = Server { request ->
            when {
                request.path == "/accounts/login/" && request.method == HttpMethod.Get -> Reply(200, loginForm, "text/html")
                request.path == "/accounts/login/" -> Reply(302, "", "text/html", listOf("Location" to "/"))
                request.path == "/settings/integrations" ->
                    Reply(302, "", "text/html", listOf("Location" to "https://auth.example.com/auth/resource/abc?redirect=x"))
                else -> Reply(404)
            }
        }
        val api = YamtrackApiClient(YamtrackAuthStore(MemoryPersistence(), 1), server.client)
        try {
            api.exchangePassword("https://yt.example.com", "ahmed", "right")
            fail("expected a sign-in failure")
        } catch (error: YamtrackAuthException) {
            assertEquals(YamtrackAuthError.INTEGRATIONS_BLOCKED, error.error)
        }
    }

    @Test
    fun readsCookiesJoinedByTheEngine() {
        val joined = YamtrackResponse(200, "", null, cookies = listOf("csrftoken=a1; expires=Wed, 29 Dec 2027 08:00:00 GMT; Path=/, sessionid=b2; Path=/"))
        assertEquals(mapOf("csrftoken" to "a1", "sessionid" to "b2"), joined.cookieValues())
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
