package com.nuvio.app.features.yamtrack

import com.nuvio.app.core.network.createApiHttpClient
import com.nuvio.app.core.network.readBoundedResponseBody
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.prepareRequest
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.content.TextContent
import io.ktor.http.contentLength
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

internal data class YamtrackResponse(
    val status: Int,
    val body: String,
    val contentType: String?,
) {
    fun json(): JsonObject? = runCatching { yamtrackJson.parseToJsonElement(body) as? JsonObject }.getOrNull()

    val isHtml: Boolean
        get() = contentType?.contains("html", ignoreCase = true) == true ||
            body.trimStart().startsWith("<", ignoreCase = true)

    /** The official API reports errors as {"detail": ...} or {"errors": {...}}. */
    fun errorMessage(): String? {
        val root = json() ?: return null
        (root["detail"] as? JsonPrimitive)?.contentOrNull?.let { return it }
        val errors = root["errors"] as? JsonObject ?: return null
        return errors.values.firstNotNullOfOrNull { value ->
            when (value) {
                is JsonPrimitive -> value.contentOrNull
                is kotlinx.serialization.json.JsonArray -> value.firstOrNull()?.jsonPrimitive?.contentOrNull
                else -> null
            }
        }
    }

    fun string(key: String): String? = (json()?.get(key) as? JsonPrimitive)?.contentOrNull
}

internal enum class YamtrackServerCheck { OK, NOT_YAMTRACK, NEEDS_FORK, BLOCKED_BY_PROXY, UNREACHABLE }

internal class YamtrackApiClient(
    private val store: YamtrackAuthStore,
    private val client: HttpClient = createApiHttpClient(),
) {
    /** Checks that the address is a Yamtrack server running the fork's extras. */
    suspend fun checkServer(serverUrl: String): YamtrackServerCheck {
        val ext = try {
            send(serverUrl, HttpMethod.Get, YamtrackConfig.EXT_PATH + "info", null, null)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            return YamtrackServerCheck.UNREACHABLE
        }
        if (ext.status in 200..299 && ext.string("service") == YamtrackConfig.EXT_SERVICE) return YamtrackServerCheck.OK
        if (ext.isHtml) return YamtrackServerCheck.BLOCKED_BY_PROXY
        if (ext.status == 401 || ext.status == 403) return YamtrackServerCheck.BLOCKED_BY_PROXY
        // No extras: is it a stock Yamtrack (official API only) or something else entirely?
        val official = try {
            send(serverUrl, HttpMethod.Get, YamtrackConfig.OFFICIAL_PATH + "info/", null, null)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            return YamtrackServerCheck.NOT_YAMTRACK
        }
        return if (official.status in 200..299 && official.json() != null) {
            YamtrackServerCheck.NEEDS_FORK
        } else {
            YamtrackServerCheck.NOT_YAMTRACK
        }
    }

    /** Exchanges a username and password for the user's API token. */
    suspend fun exchangePassword(serverUrl: String, username: String, password: String): Pair<String, String?> {
        val body = kotlinx.serialization.json.buildJsonObject {
            put("username", JsonPrimitive(username))
            put("password", JsonPrimitive(password))
        }
        val response = send(serverUrl, HttpMethod.Post, YamtrackConfig.EXT_PATH + "auth/token", body, null)
        when {
            response.status == 401 || response.status == 400 ->
                throw YamtrackAuthException(YamtrackAuthError.INVALID_CREDENTIALS)
            response.status == 429 -> throw YamtrackAuthException(YamtrackAuthError.RATE_LIMITED)
            response.status !in 200..299 -> throw YamtrackApiException(response.status, response.errorMessage())
        }
        val token = response.string("token")?.takeIf(String::isNotBlank)
            ?: throw YamtrackApiException(response.status, "Yamtrack did not return a token")
        return token to response.string("username")
    }

    /** True when the token is accepted by the official API. */
    suspend fun verifyToken(serverUrl: String, token: String): Boolean {
        val response = send(serverUrl, HttpMethod.Get, YamtrackConfig.OFFICIAL_PATH + "media/?limit=1", null, token)
        return when {
            response.status in 200..299 -> true
            response.status == 401 || response.status == 403 -> false
            else -> throw YamtrackApiException(response.status, response.errorMessage())
        }
    }

    /**
     * POST to the extras with the profile's token. A 401 means the token was revoked
     * (regenerated in Yamtrack's settings), so the profile is signed out. 404 is returned to the
     * caller: it means Yamtrack could not match the IDs, which is not an error worth retrying.
     */
    suspend fun postExt(scope: YamtrackAuthScope, path: String, body: JsonElement): YamtrackResponse {
        var attempt = 0
        while (true) {
            attempt += 1
            store.checkScope(scope)
            val (serverUrl, token) = store.credentials()
                ?: throw YamtrackAuthException(YamtrackAuthError.AUTHORIZATION_REVOKED)
            val response = try {
                send(serverUrl, HttpMethod.Post, YamtrackConfig.EXT_PATH + path, body, token)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (attempt >= MAX_ATTEMPTS) throw error
                delay(RETRY_DELAY_MS * attempt)
                continue
            }
            store.checkScope(scope)
            when {
                response.status == 401 -> {
                    store.clearAuth(scope, YamtrackAuthError.AUTHORIZATION_REVOKED, token)
                    throw YamtrackAuthException(YamtrackAuthError.AUTHORIZATION_REVOKED)
                }
                response.status in 200..299 || response.status == 404 || response.status == 400 -> return response
                response.isHtml -> throw YamtrackAuthException(YamtrackAuthError.BLOCKED_BY_PROXY)
                (response.status >= 500 || response.status == 429) && attempt < MAX_ATTEMPTS ->
                    delay(RETRY_DELAY_MS * attempt)
                else -> throw YamtrackApiException(response.status, response.errorMessage())
            }
        }
    }

    private suspend fun send(
        serverUrl: String,
        requestMethod: HttpMethod,
        path: String,
        body: JsonElement?,
        token: String?,
    ): YamtrackResponse {
        val url = serverUrl.trimEnd('/') + "/" + path
        return client.prepareRequest(url) {
            method = requestMethod
            header("Accept", "application/json")
            header("User-Agent", YamtrackConfig.USER_AGENT)
            token?.let { header("Authorization", "Bearer $it") }
            body?.let { setBody(TextContent(it.toString(), ContentType.Application.Json)) }
        }.execute { response ->
            YamtrackResponse(
                status = response.status.value,
                body = readBoundedResponseBody(response.bodyAsChannel(), response.contentLength()),
                contentType = response.headers["Content-Type"],
            )
        }
    }

    private companion object {
        const val MAX_ATTEMPTS = 3
        const val RETRY_DELAY_MS = 2_000L
    }
}
