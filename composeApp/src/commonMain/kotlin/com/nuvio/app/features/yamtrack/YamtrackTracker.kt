package com.nuvio.app.features.yamtrack

import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.tracking.TrackingAuthProvider
import com.nuvio.app.features.tracking.TrackingCapability
import com.nuvio.app.features.tracking.TrackingProviderDescriptor
import com.nuvio.app.features.tracking.TrackingProviderId
import com.nuvio.app.features.tracking.TrackingProviderRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.time.Clock

/**
 * Yamtrack (self-hosted media tracker) as a Nuvio tracking provider.
 *
 * Records what you finish watching in Nuvio, and the watched marks you set by hand, in your
 * Yamtrack. Sign-in takes the server address and either a username and password (used once on
 * Yamtrack's sign-in page to read the account's API token) or the API token from Yamtrack's settings.
 */
object YamtrackTracker : TrackingAuthProvider {
    private val coroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val activeProfile = MutableStateFlow(ProfileRepository.activeProfileId)
    internal val store = YamtrackAuthStore(PlatformYamtrackAuthPersistence, activeProfile.value)
    internal val api = YamtrackApiClient(store)
    val writes = YamtrackTrackingWrites(store, api)
    val watchedProvider = YamtrackWatchedSyncAdapter(writes)
    val authState: StateFlow<YamtrackAuthState> = store.state
    private val authenticated = MutableStateFlow(store.state.value.isAuthenticated)
    override val isAuthenticated: StateFlow<Boolean> = authenticated.asStateFlow()
    override val accountGeneration: Long get() = store.scope().generation
    override val descriptor = TrackingProviderDescriptor(
        TrackingProviderId.YAMTRACK,
        "Yamtrack",
        setOf(
            TrackingCapability.AUTHENTICATION,
            // Needed to receive Nuvio's watched marks; Yamtrack is never offered as their source.
            TrackingCapability.WATCHED_READ,
            TrackingCapability.WATCHED_WRITE,
            TrackingCapability.SCROBBLE,
        ),
    )

    init {
        coroutineScope.launch {
            store.state.collectLatest { state ->
                authenticated.value = state.scope.profileId == activeProfile.value && state.isAuthenticated
            }
        }
    }

    fun register() {
        if (TrackingProviderRegistry.authProvider(providerId) === this) return
        TrackingProviderRegistry.register(this)
        TrackingProviderRegistry.registerHistoryWriter(writes)
        TrackingProviderRegistry.registerScrobbler(writes)
        TrackingProviderRegistry.registerWatchedProvider(watchedProvider)
    }

    fun lastServerUrl(): String? = store.lastServerUrl()

    /**
     * Signs the active profile in. Give a username and password, or leave the username empty and
     * pass the API token from Yamtrack's settings as [secret].
     */
    suspend fun connect(serverInput: String, username: String, secret: String): Boolean {
        ensureLoaded()
        val scope = store.scope()
        val user = username.trim()
        val pass = secret.trim().takeIf { user.isEmpty() } ?: secret
        if (serverInput.isBlank() || pass.isBlank()) {
            store.setError(YamtrackAuthError.MISSING_FIELDS, scope)
            return false
        }
        val serverUrl = normalizeYamtrackServerUrl(serverInput) ?: run {
            store.setError(YamtrackAuthError.INVALID_ADDRESS, scope)
            return false
        }
        store.setBusy(true, scope)
        try {
            when (api.checkServer(serverUrl)) {
                YamtrackServerCheck.OK -> Unit
                YamtrackServerCheck.API_DISABLED -> return fail(YamtrackAuthError.API_DISABLED, scope)
                YamtrackServerCheck.BLOCKED_BY_PROXY -> return fail(YamtrackAuthError.BLOCKED_BY_PROXY, scope)
                YamtrackServerCheck.NOT_YAMTRACK -> return fail(YamtrackAuthError.NOT_YAMTRACK, scope)
                YamtrackServerCheck.UNREACHABLE -> return fail(YamtrackAuthError.REQUEST_FAILED, scope)
            }
            val (token, name) = if (user.isNotEmpty()) {
                api.exchangePassword(serverUrl, user, pass)
            } else {
                if (!api.verifyToken(serverUrl, pass)) return fail(YamtrackAuthError.INVALID_TOKEN, scope)
                pass to null
            }
            if (!store.isCurrent(scope)) return false
            val connectedAt = Clock.System.now().toEpochMilliseconds()
            if (!store.authorize(serverUrl, token, name ?: user.takeIf(String::isNotEmpty), connectedAt, scope)) return false
            authenticated.value = store.state.value.isAuthenticated
            return true
        } catch (error: CancellationException) {
            throw error
        } catch (error: YamtrackAuthException) {
            return fail(error.error, scope)
        } catch (_: Exception) {
            return fail(YamtrackAuthError.REQUEST_FAILED, scope)
        } finally {
            store.setBusy(false, store.scope())
        }
    }

    private fun fail(error: YamtrackAuthError, scope: YamtrackAuthScope): Boolean {
        store.setError(error, scope)
        return false
    }

    fun clearError() {
        store.setError(null, store.scope())
    }

    fun disconnect() {
        store.clearAuth(store.scope())
        authenticated.value = false
    }

    override fun ensureLoaded() {
        if (activeProfile.value != ProfileRepository.activeProfileId) onProfileChanged()
        authenticated.value = store.state.value.isAuthenticated
    }

    override fun onProfileChanged() {
        activeProfile.value = ProfileRepository.activeProfileId
        store.selectProfile(activeProfile.value)
        authenticated.value = store.state.value.isAuthenticated
    }

    override fun clearLocalState() {
        store.clearAllProfiles()
        authenticated.value = false
    }

    override fun removeStoredProfile(profileId: Int) {
        store.removeProfile(profileId)
    }
}
