package com.nuvio.app.core.network

import com.nuvio.app.core.build.AppFeaturePolicy
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class ServerCapabilities(
    val emailPasswordAuth: Boolean,
    val tvLogin: Boolean,
    val watchParty: Boolean = false,
)

data class ServerConfiguration(
    val backendUrl: String,
    val publishableKey: String,
    val capabilities: ServerCapabilities,
    val isCustom: Boolean,
    val discoveryUrl: String? = null,
    val fallbackBackendUrl: String? = null,
    /**
     * Origin (`scheme://host[:port]`) that serves the server's Tivio add-on, from the discovery field
     * `addon_origin`. Null when the server does not report one (older servers, or configurations
     * stored before the field existed): then the add-on is expected on [backendUrl].
     */
    val addonOrigin: String? = null,
) {
    /** The URL the Tivio add-on trust is anchored to: [addonOrigin], or [backendUrl] without one. */
    val tivioAddonTrustAnchor: String
        get() = addonOrigin ?: backendUrl

    val isSecure: Boolean
        get() = backendUrl.startsWith("https://", ignoreCase = true)

    val isPublicHost: Boolean
        get() = isPublicServerHost(backendUrl)

    /** False until a self-hosted-only build (see [ServerConfigurationRepository.officialServerAvailable]) has a server. */
    val isConfigured: Boolean
        get() = backendUrl != UNCONFIGURED_BACKEND_URL
}

/**
 * Placeholder for builds without an official backend before the user has entered a server.
 * `.invalid` never resolves, so the Supabase client can be created but reaches nothing.
 */
internal const val UNCONFIGURED_BACKEND_URL = "https://server-not-configured.invalid"

object ServerConfigurationRepository {
    /**
     * Builds without NUVIO_SUPABASE_URL (Tivio) only connect to self-hosted servers:
     * the user enters one on first start and there is no official server to switch to.
     */
    val officialServerAvailable: Boolean
        get() = SupabaseConfig.URL.isNotBlank()

    private val _active = MutableStateFlow(loadActiveConfiguration())
    val active: StateFlow<ServerConfiguration> = _active.asStateFlow()

    fun saveCustom(configuration: ServerConfiguration): Boolean {
        if (!AppFeaturePolicy.customServerConnectionsEnabled) return false
        if (!ServerConfigurationStorage.saveCustom(configuration)) return false
        _active.value = configuration
        return true
    }

    fun useOfficial(): Boolean {
        if (!officialServerAvailable) return false
        if (!ServerConfigurationStorage.useOfficial()) return false
        _active.value = officialConfiguration()
        return true
    }

    private fun loadActiveConfiguration(): ServerConfiguration {
        if (!AppFeaturePolicy.customServerConnectionsEnabled) return officialConfiguration()
        return ServerConfigurationStorage.loadCustom() ?: officialConfiguration()
    }
}

/**
 * Rebuilds a stored custom server configuration from the raw values the platform storage read.
 * Returns null when a required value is missing. [addonOrigin] is absent in configurations stored
 * before the field existed and is re-validated here, so a missing or invalid value becomes null.
 */
internal fun restoreStoredServerConfiguration(
    backendUrl: String?,
    publishableKey: String?,
    emailPasswordAuth: Boolean,
    tvLogin: Boolean,
    watchParty: Boolean,
    discoveryUrl: String?,
    addonOrigin: String?,
): ServerConfiguration? {
    val backend = backendUrl?.trim().orEmpty()
    val key = publishableKey?.trim().orEmpty()
    if (backend.isBlank() || key.isBlank() || !emailPasswordAuth) return null
    return ServerConfiguration(
        backendUrl = backend,
        publishableKey = key,
        capabilities = ServerCapabilities(
            emailPasswordAuth = emailPasswordAuth,
            tvLogin = tvLogin,
            watchParty = watchParty,
        ),
        isCustom = true,
        discoveryUrl = discoveryUrl,
        addonOrigin = ServerDiscoveryPolicy.normalizeAddonOrigin(addonOrigin),
    )
}

internal fun officialConfiguration(): ServerConfiguration =
    if (ServerConfigurationRepository.officialServerAvailable) builtInConfiguration() else unconfiguredServer()

private fun unconfiguredServer() = ServerConfiguration(
    backendUrl = UNCONFIGURED_BACKEND_URL,
    publishableKey = "not-configured",
    capabilities = ServerCapabilities(emailPasswordAuth = true, tvLogin = false),
    isCustom = false,
)

private fun builtInConfiguration() = ServerConfiguration(
    backendUrl = SupabaseConfig.URL.trim().trimEnd('/'),
    publishableKey = SupabaseConfig.ANON_KEY.trim(),
    capabilities = ServerCapabilities(
        emailPasswordAuth = true,
        tvLogin = true,
        watchParty = true,
    ),
    isCustom = false,
    fallbackBackendUrl = SupabaseConfig.FALLBACK_URL.trim().trimEnd('/').takeIf { it.isNotBlank() },
)

internal fun isPublicServerHost(url: String): Boolean {
    val host = runCatching { io.ktor.http.Url(url).host.lowercase() }.getOrNull() ?: return true
    if (host == "localhost" || host.endsWith(".local") || host == "::1") return false
    if (host.startsWith("127.") || host.startsWith("10.") || host.startsWith("192.168.")) return false
    val parts = host.split('.')
    if (parts.size == 4) {
        val first = parts[0].toIntOrNull()
        val second = parts[1].toIntOrNull()
        if (first == 172 && second != null && second in 16..31) return false
        if (first == 169 && second == 254) return false
    }
    return true
}
