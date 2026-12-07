package com.nuvio.app.core.network

import com.nuvio.app.features.addons.httpRequestRaw
import io.ktor.http.Url
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

enum class ServerDiscoveryFailure {
    InvalidUrl,
    OfficialServer,
    ConnectionFailed,
    HttpError,
    ResponseTooLarge,
    InvalidDocument,
    UnsupportedVersion,
    WrongService,
    NotSelfHosted,
    MissingConfiguration,
    UnsupportedAuthentication,
    /** The address answered 404 at `/.well-known/tivio`: there is no Tivio server at this address. */
    NotTivioServer,
}

class ServerDiscoveryException(
    val failure: ServerDiscoveryFailure,
    val statusCode: Int? = null,
    cause: Throwable? = null,
) : Exception(failure.name, cause)

@Serializable
private data class DiscoveryDocument(
    val version: Int,
    val service: String,
    @SerialName("self_hosted") val selfHosted: Boolean,
    @SerialName("backend_url") val backendUrl: String,
    @SerialName("publishable_key") val publishableKey: String,
    val capabilities: DiscoveryCapabilities,
    /**
     * Origin of the Tivio add-on; optional (older servers omit it, then it is [backendUrl]). Read as
     * a raw element so a value of the wrong type is ignored instead of rejecting the whole document.
     */
    @SerialName("addon_origin") val addonOrigin: JsonElement? = null,
)

@Serializable
private data class DiscoveryCapabilities(
    @SerialName("email_password_auth") val emailPasswordAuth: Boolean = false,
    @SerialName("tv_login") val tvLogin: Boolean = false,
    @SerialName("watch_party") val watchParty: Boolean = false,
)

internal object ServerDiscoveryPolicy {
    /** Tivio servers only answer here; the old `/.well-known/nuvio` address is never requested. */
    internal const val discoveryPath = "/.well-known/tivio"
    internal const val expectedService = "tivio"
    private const val legacyDiscoveryPath = "/.well-known/nuvio"
    private val json = Json { ignoreUnknownKeys = true }

    fun discoveryUrl(input: String): String {
        val normalized = input.trim()
        if (normalized.isBlank()) throw ServerDiscoveryException(ServerDiscoveryFailure.InvalidUrl)
        val withScheme = if (normalized.contains("://")) normalized else "https://$normalized"
        val parsed = parseHttpUrl(withScheme, ServerDiscoveryFailure.InvalidUrl)
        if (authorityOf(withScheme).contains('@')) {
            throw ServerDiscoveryException(ServerDiscoveryFailure.InvalidUrl)
        }
        // A pasted old discovery address is reduced to its base, so only the Tivio path is requested.
        val basePath = parsed.encodedPath.trimEnd('/')
            .removeSuffix(discoveryPath)
            .removeSuffix(legacyDiscoveryPath)
            .trimEnd('/')
        val resolvedPath = if (basePath.isBlank()) discoveryPath else "$basePath$discoveryPath"
        return originOf(parsed) + resolvedPath
    }

    fun parse(discoveryUrl: String, document: String): ServerConfiguration {
        val payload = runCatching { json.decodeFromString<DiscoveryDocument>(document) }
            .getOrElse {
                throw ServerDiscoveryException(ServerDiscoveryFailure.InvalidDocument, cause = it)
            }
        if (payload.version != 1) {
            throw ServerDiscoveryException(ServerDiscoveryFailure.UnsupportedVersion)
        }
        if (!payload.service.trim().equals(expectedService, ignoreCase = true)) {
            throw ServerDiscoveryException(ServerDiscoveryFailure.WrongService)
        }
        if (!payload.selfHosted) {
            throw ServerDiscoveryException(ServerDiscoveryFailure.NotSelfHosted)
        }
        val backendUrl = normalizeBackendUrl(payload.backendUrl)
        val key = payload.publishableKey.trim()
        if (key.isBlank()) {
            throw ServerDiscoveryException(ServerDiscoveryFailure.MissingConfiguration)
        }
        if (!payload.capabilities.emailPasswordAuth) {
            throw ServerDiscoveryException(ServerDiscoveryFailure.UnsupportedAuthentication)
        }
        return ServerConfiguration(
            backendUrl = backendUrl,
            publishableKey = key,
            capabilities = ServerCapabilities(
                emailPasswordAuth = payload.capabilities.emailPasswordAuth,
                tvLogin = payload.capabilities.tvLogin,
                watchParty = payload.capabilities.watchParty,
            ),
            isCustom = true,
            discoveryUrl = discoveryUrl,
            addonOrigin = normalizeAddonOrigin(
                (payload.addonOrigin as? JsonPrimitive)?.takeIf { it.isString }?.content,
            ),
        )
    }

    /**
     * The origin (`scheme://host[:port]`, default port omitted, host lower-case) of an absolute
     * http(s) [value], or null when it is missing or not usable as a trust anchor (no explicit
     * scheme, other scheme, no host, user info, query or fragment). A path is dropped: only the
     * origin is compared.
     */
    fun normalizeAddonOrigin(value: String?): String? {
        val normalized = value?.trim().orEmpty()
        // Without an explicit scheme Ktor would fill in defaults (e.g. host "localhost"): refuse.
        if (
            !normalized.startsWith("https://", ignoreCase = true) &&
            !normalized.startsWith("http://", ignoreCase = true)
        ) {
            return null
        }
        val parsed = runCatching { Url(normalized) }.getOrNull() ?: return null
        val scheme = parsed.protocol.name.lowercase()
        if (scheme != "http" && scheme != "https") return null
        if (parsed.host.isBlank()) return null
        // Ktor fills in "localhost" when the host is missing (e.g. "https://"): refuse that.
        if (!hasExplicitHost(normalized, parsed)) return null
        if (
            authorityOf(normalized).contains('@') ||
            normalized.contains('?') ||
            normalized.contains('#')
        ) {
            return null
        }
        return originOf(parsed).lowercase()
    }

    /**
     * True only when this build ships a built-in server and [candidateUrl] points at it.
     * Tivio builds have none, so e.g. a Nuvio address is just "not a Tivio server".
     */
    fun isOfficial(candidateUrl: String, officialBackendUrl: String = SupabaseConfig.URL): Boolean =
        officialBackendUrl.isNotBlank() && matchesBackend(candidateUrl, officialBackendUrl)

    private fun matchesBackend(candidateUrl: String, backendUrl: String): Boolean {
        val candidate = runCatching { Url(candidateUrl) }.getOrNull() ?: return false
        val backend = runCatching { Url(backendUrl) }.getOrNull() ?: return false
        return candidate.host.equals(backend.host, ignoreCase = true) && candidate.port == backend.port
    }

    private fun normalizeBackendUrl(value: String): String {
        val normalized = value.trim()
        val parsed = parseHttpUrl(normalized, ServerDiscoveryFailure.MissingConfiguration)
        if (
            authorityOf(normalized).contains('@') ||
            parsed.parameters.entries().isNotEmpty() ||
            parsed.fragment.isNotBlank()
        ) {
            throw ServerDiscoveryException(ServerDiscoveryFailure.MissingConfiguration)
        }
        return (originOf(parsed) + parsed.encodedPath).trimEnd('/')
    }

    private fun parseHttpUrl(value: String, failure: ServerDiscoveryFailure): Url {
        val parsed = runCatching { Url(value) }.getOrElse {
            throw ServerDiscoveryException(failure, cause = it)
        }
        if (parsed.protocol.name != "http" && parsed.protocol.name != "https") {
            throw ServerDiscoveryException(failure)
        }
        if (parsed.host.isBlank()) throw ServerDiscoveryException(failure)
        // Ktor fills in "localhost" when the host is missing (e.g. "https://"): refuse that.
        if (!hasExplicitHost(value, parsed)) throw ServerDiscoveryException(failure)
        return parsed
    }

    private fun originOf(url: Url): String {
        val defaultPort = if (url.protocol.name == "https") 443 else 80
        // Ktor keeps the brackets of an IPv6 host ("[::1]"); add them only if missing.
        val host = if (':' in url.host && !url.host.startsWith('[')) "[${url.host}]" else url.host
        val port = if (url.port == defaultPort) "" else ":${url.port}"
        return "${url.protocol.name}://$host$port"
    }

    private fun authorityOf(value: String): String =
        value.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore('#')
}

/**
 * The host exactly as written in the authority of [url] (`scheme://[userinfo@]host[:port]`, ended
 * by the first `/`, `?`, `#` or `\`), brackets kept for IPv6; null when there is no `://`, the host
 * is blank, or the part after the host is not an optional `:port`.
 */
internal fun explicitUrlHost(url: String): String? {
    val afterScheme = url.substringAfter("://", missingDelimiterValue = "")
    if (afterScheme.isEmpty()) return null
    val end = afterScheme.indexOfFirst { it == '/' || it == '?' || it == '#' || it == '\\' }
    val authority = (if (end < 0) afterScheme else afterScheme.substring(0, end)).substringAfterLast('@')
    val host: String
    val rest: String
    if (authority.startsWith('[')) {
        val close = authority.indexOf(']')
        if (close < 0) return null
        host = authority.substring(0, close + 1)
        rest = authority.substring(close + 1)
    } else {
        host = authority.substringBefore(':')
        rest = authority.substring(host.length)
    }
    if (host.isBlank() || host == "[]") return null
    if (rest.isNotEmpty() && !(rest.startsWith(':') && rest.length > 1 && rest.drop(1).all { it.isDigit() })) {
        return null
    }
    return host
}

/**
 * Whether [parsed] (Ktor's parse of [raw]) has the host that [raw] really contains. Ktor substitutes
 * "localhost" for a missing host, so `https://`, `https://:443` or `https:///x` must not pass.
 */
internal fun hasExplicitHost(raw: String, parsed: Url): Boolean {
    val written = explicitUrlHost(raw.trim()) ?: return false
    val parsedHost = parsed.host
    return parsedHost.equals(written, ignoreCase = true) ||
        parsedHost.equals(written.removePrefix("[").removeSuffix("]"), ignoreCase = true)
}

object ServerDiscoveryService {
    private const val requestTimeoutMs = 15_000L
    private const val maxDocumentBytes = 64 * 1024

    suspend fun discover(input: String): Result<ServerConfiguration> = runCatching {
        val discoveryUrl = ServerDiscoveryPolicy.discoveryUrl(input)
        if (ServerDiscoveryPolicy.isOfficial(discoveryUrl)) {
            throw ServerDiscoveryException(ServerDiscoveryFailure.OfficialServer)
        }
        val response = try {
            withTimeout(requestTimeoutMs) {
                httpRequestRaw(
                    method = "GET",
                    url = discoveryUrl,
                    headers = mapOf(
                        "Accept" to "application/json",
                        "User-Agent" to tivioUserAgent(),
                    ),
                    body = "",
                    maxResponseBodyBytes = maxDocumentBytes + 1,
                )
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            throw ServerDiscoveryException(ServerDiscoveryFailure.ConnectionFailed, cause = error)
        }
        if (response.status == 404) {
            throw ServerDiscoveryException(
                failure = ServerDiscoveryFailure.NotTivioServer,
                statusCode = response.status,
            )
        }
        if (response.status !in 200..299) {
            throw ServerDiscoveryException(
                failure = ServerDiscoveryFailure.HttpError,
                statusCode = response.status,
            )
        }
        if (
            discoveryUrl.startsWith("https://", ignoreCase = true) &&
            !response.url.startsWith("https://", ignoreCase = true)
        ) {
            throw ServerDiscoveryException(ServerDiscoveryFailure.ConnectionFailed)
        }
        if (response.body.encodeToByteArray().size > maxDocumentBytes) {
            throw ServerDiscoveryException(ServerDiscoveryFailure.ResponseTooLarge)
        }
        ServerDiscoveryPolicy.parse(discoveryUrl, response.body)
    }.onFailure { if (it is CancellationException) throw it }
}
