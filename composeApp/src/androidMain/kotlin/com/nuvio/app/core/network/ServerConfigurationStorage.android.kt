package com.nuvio.app.core.network

import android.content.Context
import android.content.SharedPreferences

internal actual object ServerConfigurationStorage {
    private const val preferencesName = "server_configuration"
    private const val customEnabledKey = "custom_enabled"
    private const val backendUrlKey = "backend_url"
    private const val publishableKey = "publishable_key"
    private const val emailPasswordAuthKey = "email_password_auth"
    private const val tvLoginKey = "tv_login"
    private const val watchPartyKey = "watch_party"
    private const val discoveryUrlKey = "discovery_url"
    private const val addonOriginKey = "addon_origin"

    private var preferences: SharedPreferences? = null

    fun initialize(context: Context) {
        preferences = context.getSharedPreferences(preferencesName, Context.MODE_PRIVATE)
    }

    actual fun loadCustom(): ServerConfiguration? {
        val values = preferences ?: return null
        if (!values.getBoolean(customEnabledKey, false)) return null
        return restoreStoredServerConfiguration(
            backendUrl = values.getString(backendUrlKey, null),
            publishableKey = values.getString(publishableKey, null),
            emailPasswordAuth = values.getBoolean(emailPasswordAuthKey, false),
            tvLogin = values.getBoolean(tvLoginKey, false),
            watchParty = values.getBoolean(watchPartyKey, false),
            discoveryUrl = values.getString(discoveryUrlKey, null),
            // Absent in configurations saved before the field existed: then null (backend URL).
            addonOrigin = values.getString(addonOriginKey, null),
        )
    }

    actual fun saveCustom(configuration: ServerConfiguration): Boolean =
        preferences
            ?.edit()
            ?.putBoolean(customEnabledKey, true)
            ?.putString(backendUrlKey, configuration.backendUrl)
            ?.putString(publishableKey, configuration.publishableKey)
            ?.putBoolean(emailPasswordAuthKey, configuration.capabilities.emailPasswordAuth)
            ?.putBoolean(tvLoginKey, configuration.capabilities.tvLogin)
            ?.putBoolean(watchPartyKey, configuration.capabilities.watchParty)
            ?.putString(discoveryUrlKey, configuration.discoveryUrl)
            ?.putString(addonOriginKey, configuration.addonOrigin)
            ?.commit() == true

    actual fun useOfficial(): Boolean = preferences?.edit()?.clear()?.commit() == true
}
