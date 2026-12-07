package com.nuvio.app.core.network

import platform.Foundation.NSUserDefaults

internal actual object ServerConfigurationStorage {
    private const val customEnabledKey = "server_custom_enabled"
    private const val backendUrlKey = "server_backend_url"
    private const val publishableKey = "server_publishable_key"
    private const val emailPasswordAuthKey = "server_email_password_auth"
    private const val tvLoginKey = "server_tv_login"
    private const val watchPartyKey = "server_watch_party"
    private const val discoveryUrlKey = "server_discovery_url"
    private const val addonOriginKey = "server_addon_origin"

    actual fun loadCustom(): ServerConfiguration? {
        val values = NSUserDefaults.standardUserDefaults
        if (!values.boolForKey(customEnabledKey)) return null
        return restoreStoredServerConfiguration(
            backendUrl = values.stringForKey(backendUrlKey),
            publishableKey = values.stringForKey(publishableKey),
            emailPasswordAuth = values.boolForKey(emailPasswordAuthKey),
            tvLogin = values.boolForKey(tvLoginKey),
            watchParty = values.boolForKey(watchPartyKey),
            discoveryUrl = values.stringForKey(discoveryUrlKey),
            // Absent in configurations saved before the field existed: then null (backend URL).
            addonOrigin = values.stringForKey(addonOriginKey),
        )
    }

    actual fun saveCustom(configuration: ServerConfiguration): Boolean {
        val values = NSUserDefaults.standardUserDefaults
        values.setBool(true, forKey = customEnabledKey)
        values.setObject(configuration.backendUrl, forKey = backendUrlKey)
        values.setObject(configuration.publishableKey, forKey = publishableKey)
        values.setBool(configuration.capabilities.emailPasswordAuth, forKey = emailPasswordAuthKey)
        values.setBool(configuration.capabilities.tvLogin, forKey = tvLoginKey)
        values.setBool(configuration.capabilities.watchParty, forKey = watchPartyKey)
        values.setObject(configuration.discoveryUrl, forKey = discoveryUrlKey)
        values.setObject(configuration.addonOrigin, forKey = addonOriginKey)
        return values.synchronize()
    }

    actual fun useOfficial(): Boolean {
        val values = NSUserDefaults.standardUserDefaults
        values.removeObjectForKey(customEnabledKey)
        values.removeObjectForKey(backendUrlKey)
        values.removeObjectForKey(publishableKey)
        values.removeObjectForKey(emailPasswordAuthKey)
        values.removeObjectForKey(tvLoginKey)
        values.removeObjectForKey(watchPartyKey)
        values.removeObjectForKey(discoveryUrlKey)
        values.removeObjectForKey(addonOriginKey)
        return values.synchronize()
    }
}
