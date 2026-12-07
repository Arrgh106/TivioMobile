package com.nuvio.app.features.addons

import com.nuvio.app.features.streams.redactedForLogs
import co.touchlab.kermit.Logger
import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.core.auth.AuthState
import com.nuvio.app.core.network.ServerConfigurationRepository
import com.nuvio.app.core.network.SupabaseProvider
import com.nuvio.app.core.sync.putSyncOriginClientId
import com.nuvio.app.features.profiles.ProfileRepository
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.query.Order
import io.github.jan.supabase.postgrest.rpc
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Clock
import kotlin.time.Instant
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.getString

@Serializable
private data class AddonRow(
    val url: String,
    val name: String? = null,
    val enabled: Boolean = true,
    @SerialName("sort_order") val sortOrder: Int = 0,
)

@Serializable
private data class AddonPushItem(
    val url: String,
    val name: String = "",
    val enabled: Boolean = true,
    @SerialName("sort_order") val sortOrder: Int = 0,
)

private const val ADDON_PUSH_DEBOUNCE_MS = 500L

/** Minimum time between two silent manifest refreshes (app start / foreground). */
internal val ADDON_MANIFEST_SILENT_REFRESH_MIN_INTERVAL = 60.seconds

/** While a new profile has no add-ons yet, re-pull the list this often ... */
internal const val ADDON_PROVISIONING_POLL_INTERVAL_MS = 15_000L

/** ... for at most this long (restarted on every return to the foreground). */
internal const val ADDON_PROVISIONING_POLL_WINDOW_MS = 180_000L

/** How long `addAddon` waits for manifests still loading before deciding on "only Tivio". */
private const val ADDON_ONLY_TIVIO_DECISION_WAIT_MS = 5_000L

/** A profile created at most this long ago (either direction, for clock skew) counts as new. */
internal const val ADDON_PROVISIONING_NEW_PROFILE_WINDOW_MS = 10 * 60_000L

/**
 * Whether a signed-in profile is still waiting for the server to provision its add-on list (the
 * Tivio row arrives within about a minute for a new profile). [eligible] means a registered account
 * whose add-on list was pulled successfully from the server for the current profile; [plausible] is
 * [isAddonProvisioningPlausible] for that profile. Otherwise an empty list is just "no add-ons".
 */
internal fun isAwaitingAddonProvisioning(
    eligible: Boolean,
    addons: List<ManagedAddon>,
    plausible: Boolean = true,
): Boolean = eligible && plausible && addons.isEmpty()

/**
 * Whether an empty add-on list plausibly means "the server is still setting this profile up" rather
 * than "this profile has no add-ons on purpose":
 * - the last known `only_tivio` is true: then the server gives every profile the Tivio row, so an
 *   empty list can only be a profile it has not reached yet; or
 * - the profile was created within [ADDON_PROVISIONING_NEW_PROFILE_WINDOW_MS] (covers a profile
 *   created in this app session as well as one just created on another device).
 * An older profile with unknown or false `only_tivio` and no add-ons shows the usual empty state.
 */
internal fun isAddonProvisioningPlausible(
    lastKnownOnlyTivio: Boolean?,
    profileCreatedAtEpochMs: Long?,
    nowEpochMs: Long,
): Boolean {
    if (lastKnownOnlyTivio == true) return true
    val createdAt = profileCreatedAtEpochMs ?: return false
    val age = nowEpochMs - createdAt
    return age in -ADDON_PROVISIONING_NEW_PROFILE_WINDOW_MS..ADDON_PROVISIONING_NEW_PROFILE_WINDOW_MS
}

/**
 * Whether add-on installs are refused. True when the loaded list is "only Tivio" (see
 * [isOnlyTivioAddonList] / [tivioRequiresOnlyTivio]), and also when the profile's last known
 * `only_tivio` was true and no loaded trusted Tivio manifest says otherwise right now (its manifest
 * failed or is still loading): a failed manifest must not reopen installs. Only the trusted Tivio
 * add-on (served from the trust anchor [backendUrl], see [configuredTivioAddonOrigin]) counts; with
 * no configured server nothing is blocked.
 */
internal fun isAddonInstallBlockedFor(
    addons: List<ManagedAddon>,
    lastKnownOnlyTivio: Boolean?,
    backendUrl: String?,
): Boolean {
    if (!isUsableTivioBackendUrl(backendUrl)) return false
    if (isOnlyTivioAddonList(addons, backendUrl) || addons.tivioRequiresOnlyTivio(backendUrl)) return true
    if (lastKnownOnlyTivio != true) return false
    return addons.none { addon -> addon.isTrustedTivio(backendUrl) }
}

/**
 * The `only_tivio` of the first loaded trusted Tivio manifest in [addons] (see [isTrustedTivio]), or
 * null when none is loaded. An add-on that only claims the Tivio id is ignored.
 */
internal fun List<ManagedAddon>.loadedTivioOnlyTivio(backendUrl: String?): Boolean? =
    firstOrNull { addon -> addon.isTrustedTivio(backendUrl) }?.manifest?.behaviorHints?.onlyTivio

/**
 * Whether [removeAddon] must refuse to remove [manifestUrl]: only while the account is "only Tivio"
 * and only for the trusted Tivio add-on itself. Any other add-on (also one that merely claims the
 * Tivio id) can always be removed.
 */
internal fun isAddonRemovalBlockedFor(
    addons: List<ManagedAddon>,
    manifestUrl: String,
    backendUrl: String?,
): Boolean {
    val onlyTivio = isOnlyTivioAddonList(addons, backendUrl) || addons.tivioRequiresOnlyTivio(backendUrl)
    if (!onlyTivio) return false
    return addons.any { addon -> addon.manifestUrl == manifestUrl && addon.isTrustedTivio(backendUrl) }
}

internal fun shouldPushAddonsToServer(authState: AuthState): Boolean =
    authState is AuthState.Authenticated && !authState.isAnonymous

object AddonRepository {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val log = Logger.withTag("AddonRepository")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val _uiState = MutableStateFlow(AddonsUiState())
    val uiState: StateFlow<AddonsUiState> = _uiState.asStateFlow()

    private var initialized = false
    private var currentProfileId: Int = 1
    private val activeRefreshJobs = mutableMapOf<String, Job>()
    private val pushJobsByProfile = mutableMapOf<Int, Job>()

    /**
     * True when the add-on list is exactly the trusted Tivio add-on (manifest id `org.tivio.sources`
     * served by the configured backend, see [isTrustedTivio]) and its manifest reports
     * `behaviorHints.tivio.only_tivio = true`. Then add-on management is hidden, installs are
     * refused and add-on install deep links are ignored.
     */
    val isOnlyTivio: StateFlow<Boolean> = combine(_uiState, ServerConfigurationRepository.active) { state, server ->
        isOnlyTivioAddonList(state.addons, tivioAddonTrustAnchorOf(server))
    }
        .distinctUntilChanged()
        .stateIn(scope, SharingStarted.Eagerly, isOnlyTivioAddonList(_uiState.value.addons, configuredTivioAddonOrigin()))

    /** Registered account + the server list was pulled successfully for the current profile. */
    private val provisioningEligible = MutableStateFlow(false)

    /** [isAddonProvisioningPlausible] for the current profile, as of the last successful pull. */
    private val provisioningPlausible = MutableStateFlow(false)

    /**
     * The last `only_tivio` a loaded Tivio manifest reported, per profile, for this app session (not
     * persisted). Keeps installs blocked while the Tivio manifest fails to load.
     */
    private val lastKnownOnlyTivioByProfile = MutableStateFlow<Map<Int, Boolean>>(emptyMap())

    /**
     * True while a signed-in profile has zero add-ons and is plausibly being set up by the server
     * (see [isAddonProvisioningPlausible]: a new profile, or an "only Tivio" account where every
     * profile gets the Tivio row within about a minute). Not an error: show a "setting up" state.
     * While true the list is re-pulled every 15 s for a few minutes and again on every return to the
     * foreground. A profile that has no add-ons on purpose shows the usual empty state instead.
     */
    val awaitingProvisioning: StateFlow<Boolean> = combine(
        provisioningEligible,
        provisioningPlausible,
        _uiState,
    ) { eligible, plausible, state ->
        isAwaitingAddonProvisioning(eligible, state.addons, plausible)
    }
        .distinctUntilChanged()
        .stateIn(scope, SharingStarted.Eagerly, false)

    private val _provisioningPolling = MutableStateFlow(false)

    /** True while the automatic re-pull of an empty add-on list is running (see [awaitingProvisioning]). */
    val provisioningPolling: StateFlow<Boolean> = _provisioningPolling.asStateFlow()

    private var provisioningPollJob: Job? = null
    private var lastSilentManifestRefresh: TimeMark? = null

    fun initialize() {
        val effectiveProfileId = resolveEffectiveProfileId(ProfileRepository.activeProfileId)
        if (initialized) return
        initialized = true
        currentProfileId = effectiveProfileId
        log.d { "initialize() — loading local addons for profile $currentProfileId" }

        val storedUrls = dedupeManifestUrls(AddonStorage.loadInstalledAddonUrls(currentProfileId))
        val enabledByUrl = loadLocalEnabledStates()
        log.d { "initialize() — local addon count: ${storedUrls.size}" }
        if (storedUrls.isEmpty()) return

        val existingByUrl = _uiState.value.addons.associateBy(ManagedAddon::manifestUrl)
        _uiState.value = AddonsUiState(
            addons = storedUrls.map { manifestUrl ->
                existingByUrl[manifestUrl].toPendingAddon(
                    manifestUrl = manifestUrl,
                    enabled = enabledByUrl[manifestUrl],
                )
            },
        )

        // App start: always ask the server (bypass the HTTP cache), the manifest can change any time.
        lastSilentManifestRefresh = TimeSource.Monotonic.markNow()
        storedUrls.forEach { manifestUrl ->
            val existing = existingByUrl[manifestUrl]
            val addon = _uiState.value.addons.firstOrNull { it.manifestUrl == manifestUrl }
            if (addon?.enabled == true && (existing == null || (addon.manifest == null && !addon.isRefreshing))) {
                refreshAddon(manifestUrl, forceRefresh = true)
            }
        }
    }

    fun onProfileChanged(profileId: Int) {
        val effectiveProfileId = resolveEffectiveProfileId(profileId)
        if (effectiveProfileId == currentProfileId && initialized) return
        cancelActiveRefreshes()
        stopProvisioningPoll()
        provisioningEligible.value = false
        provisioningPlausible.value = false
        currentProfileId = effectiveProfileId
        initialized = false
        _uiState.value = AddonsUiState()
    }

    fun clearLocalState() {
        cancelActiveRefreshes()
        pushJobsByProfile.values.forEach(Job::cancel)
        pushJobsByProfile.clear()
        stopProvisioningPoll()
        provisioningEligible.value = false
        provisioningPlausible.value = false
        lastKnownOnlyTivioByProfile.value = emptyMap()
        lastSilentManifestRefresh = null
        currentProfileId = 1
        initialized = false
        _uiState.value = AddonsUiState()
    }

    suspend fun pullFromServer(profileId: Int) {
        val effectiveProfileId = resolveEffectiveProfileId(profileId)
        if (effectiveProfileId != currentProfileId) {
            // Eligibility belongs to the profile whose list was pulled; a new profile starts over.
            provisioningEligible.value = false
            provisioningPlausible.value = false
        }
        currentProfileId = effectiveProfileId
        log.i { "pullFromServer() — profileId=$profileId, initialized=$initialized" }
        runCatching {
            val rows = SupabaseProvider.client.postgrest
                .from("addons")
                .select {
                    filter { eq("profile_id", currentProfileId) }
                    order("sort_order", Order.ASCENDING)
                }
                .decodeList<AddonRow>()

            val rowsByUrl = linkedMapOf<String, AddonRow>()
            rows.forEach { row ->
                val manifestUrl = ensureManifestSuffix(row.url)
                if (!rowsByUrl.containsKey(manifestUrl)) {
                    rowsByUrl[manifestUrl] = row.copy(url = manifestUrl)
                }
            }

            val urls = rowsByUrl.keys.toList()
            log.i { "pullFromServer() — server returned ${rows.size} addons" }
            urls.forEachIndexed { i, u -> log.d { "  server[$i]: ${u.redactedForLogs()}" } }

            val existingByUrl = _uiState.value.addons.associateBy(ManagedAddon::manifestUrl)
            _uiState.value = AddonsUiState(
                addons = urls.map { url ->
                    val row = rowsByUrl[url]
                    existingByUrl[url].toPendingAddon(
                        manifestUrl = url,
                        userSetName = row?.name?.takeIf { it.isNotBlank() },
                        enabled = row?.enabled,
                    )
                },
            )
            persist()
            applyOnlyTivioRule()
            urls.forEach { url ->
                val existing = existingByUrl[url]
                val addon = _uiState.value.addons.firstOrNull { it.manifestUrl == url }
                if (addon?.enabled == true && (existing == null || (addon.manifest == null && !addon.isRefreshing))) {
                    refreshAddon(url, forceRefresh = true)
                }
            }
            initialized = true
            // Only a successful pull may say "the server has nothing for this profile yet"; an
            // offline/failed pull must not turn an empty local list into "setting up".
            provisioningPlausible.value = isProvisioningPlausibleNow(currentProfileId)
            provisioningEligible.value = shouldPushAddonsToServer(AuthRepository.state.value)
            log.i { "pullFromServer() — applied ${urls.size} addons to state" }
        }.onFailure { e ->
            if (e is CancellationException) throw e
            log.e(e) { "pullFromServer() — FAILED" }
        }
        ensureProvisioningPoll(restart = false, immediate = false)
    }

    /**
     * Re-fetches every enabled manifest (bypassing the HTTP cache) without touching `isRefreshing`
     * or `errorMessage`, and replaces a manifest only when the new one differs, so Home rows are not
     * reloaded for nothing. A failure keeps the previous manifest silently. Throttled to once per
     * [ADDON_MANIFEST_SILENT_REFRESH_MIN_INTERVAL] unless [force] is set.
     */
    fun refreshManifestsSilently(force: Boolean = false) {
        val last = lastSilentManifestRefresh
        if (!force && last != null && last.elapsedNow() < ADDON_MANIFEST_SILENT_REFRESH_MIN_INTERVAL) return
        lastSilentManifestRefresh = TimeSource.Monotonic.markNow()
        _uiState.value.addons
            .filter { it.enabled }
            .distinctBy { it.manifestUrl }
            .forEach { addon -> refreshSingleManifestSilently(addon.manifestUrl) }
    }

    /**
     * Call on every return to the foreground (and once at start): refreshes the manifests silently
     * (throttled) and, while [awaitingProvisioning], re-pulls the add-on list.
     */
    fun onAppForeground() {
        refreshManifestsSilently()
        ensureProvisioningPoll(restart = true, immediate = true)
    }

    /** Re-pulls an empty add-on list now and restarts the automatic re-pull (for a retry button). */
    fun retryProvisioning() {
        ensureProvisioningPoll(restart = true, immediate = true, ignoreRunning = true)
    }

    suspend fun awaitManifestsLoaded() {
        if (_uiState.value.addons.isEmpty()) return
        uiState.first { state ->
            state.addons.isEmpty() ||
                state.addons.any { it.manifest != null } ||
                state.addons.none { it.isRefreshing }
        }
    }

    private val _pendingTrackingConsent = MutableStateFlow<AddonManifest?>(null)
    val pendingTrackingConsent: StateFlow<AddonManifest?> = _pendingTrackingConsent.asStateFlow()

    fun requestTrackingConsent(manifest: AddonManifest) {
        _pendingTrackingConsent.value = manifest
    }

    fun dismissTrackingConsent() {
        _pendingTrackingConsent.value = null
    }

    suspend fun installWithTrackingConsent(manifest: AddonManifest): AddAddonResult {
        _pendingTrackingConsent.value = null
        if (isInstallBlockedNow()) return onlyTivioBlockedResult()
        if (isTivioImpersonation(manifest, manifest.transportUrl, configuredTivioAddonOrigin())) {
            return tivioImpersonationResult()
        }
        if (_uiState.value.addons.any { it.manifestUrl == manifest.transportUrl }) {
            return AddAddonResult.Error(getString(Res.string.addon_already_installed))
        }
        return installManifest(manifest.transportUrl, manifest)
    }

    /**
     * Whether installing add-ons is refused because the account only allows the Tivio add-on. Waits
     * briefly (at most 5 s) for manifests still loading, so a deep link or QR install at app start is
     * decided on the real manifest. Use it to ignore add-on install deep links/QR codes.
     */
    suspend fun isAddonInstallBlocked(): Boolean {
        if (!isOnlyTivioNow() && _uiState.value.addons.any { it.isRefreshing }) {
            withTimeoutOrNull(ADDON_ONLY_TIVIO_DECISION_WAIT_MS.milliseconds) { awaitManifestsLoaded() }
        }
        return isInstallBlockedNow()
    }

    suspend fun addAddon(rawUrl: String): AddAddonResult {
        if (isAddonInstallBlocked()) {
            log.i { "addAddon() — refused: account only allows the Tivio add-on" }
            return onlyTivioBlockedResult()
        }
        log.i { "addAddon() — rawUrl=${rawUrl.redactedForLogs()}" }
        val manifestUrl = try {
            normalizeManifestUrl(rawUrl)
        } catch (error: IllegalArgumentException) {
            return AddAddonResult.Error(error.message ?: getString(Res.string.addon_invalid_url))
        }

        if (_uiState.value.addons.any { it.manifestUrl == manifestUrl }) {
            return AddAddonResult.Error(getString(Res.string.addon_already_installed))
        }

        val manifest = try {
            withContext(Dispatchers.Default) {
                val payload = fetchAddonResponseText(manifestUrl)
                AddonManifestParser.parse(
                    manifestUrl = manifestUrl,
                    payload = payload,
                )
            }
        } catch (error: Throwable) {
            return AddAddonResult.Error(error.message ?: getString(Res.string.addon_load_manifest_failed))
        }

        if (isTivioImpersonation(manifest, manifestUrl, configuredTivioAddonOrigin())) {
            log.w { "addAddon() — refused: add-on claims the Tivio id but is not served by the configured server" }
            return tivioImpersonationResult()
        }
        if (manifest.isTrackingAddon) {
            return AddAddonResult.TrackingConsentRequired(manifest)
        }
        return installManifest(manifestUrl, manifest)
    }

    private suspend fun tivioImpersonationResult(): AddAddonResult =
        AddAddonResult.Error(getString(Res.string.addon_tivio_untrusted_origin))

    private suspend fun onlyTivioBlockedResult(): AddAddonResult =
        AddAddonResult.Error(
            message = getString(Res.string.addons_managed_by_tivio),
            blockedByOnlyTivio = true,
        )

    private suspend fun installManifest(manifestUrl: String, manifest: AddonManifest): AddAddonResult {
        if (isInstallBlockedNow()) return onlyTivioBlockedResult()
        if (isTivioImpersonation(manifest, manifestUrl, configuredTivioAddonOrigin())) {
            return tivioImpersonationResult()
        }
        _uiState.update { current ->
            current.copy(
                addons = current.addons + ManagedAddon(
                    manifestUrl = manifestUrl,
                    manifest = manifest,
                    isRefreshing = false,
                    errorMessage = null,
                ),
            )
        }
        persist()
        pushToServer()
        return AddAddonResult.Success(manifest)
    }

    fun removeAddon(manifestUrl: String) {
        // Only the trusted Tivio add-on of an "only Tivio" account is protected; anything else
        // (also an add-on that merely claims the Tivio id) can always be removed.
        if (isAddonRemovalBlockedFor(_uiState.value.addons, manifestUrl, configuredTivioAddonOrigin())) return
        log.i { "removeAddon() — ${manifestUrl.redactedForLogs()}" }
        var changed = false
        _uiState.update { current ->
            val updatedAddons = current.addons.filterNot { it.manifestUrl == manifestUrl }
            changed = updatedAddons.size != current.addons.size
            if (changed) current.copy(addons = updatedAddons) else current
        }
        if (!changed) return
        persist()
        pushToServer()
    }

    fun moveAddon(fromIndex: Int, toIndex: Int) {
        if (isOnlyTivioNow()) return
        var changed = false
        _uiState.update { current ->
            val addons = current.addons
            if (
                fromIndex !in addons.indices ||
                toIndex !in addons.indices ||
                fromIndex == toIndex
            ) {
                return@update current
            }

            val reordered = addons.toMutableList()
            val movingAddon = reordered.removeAt(fromIndex)
            reordered.add(toIndex, movingAddon)
            changed = true
            current.copy(addons = reordered)
        }
        if (!changed) return
        persist()
        pushToServer()
    }

    fun setAddonEnabled(manifestUrl: String, enabled: Boolean) {
        if (isOnlyTivioNow()) return
        var shouldRefresh = false
        var changed = false
        _uiState.update { current ->
            current.copy(
                addons = current.addons.map { addon ->
                    if (addon.manifestUrl != manifestUrl || addon.enabled == enabled) {
                        addon
                    } else {
                        changed = true
                        shouldRefresh = enabled && addon.manifest == null && !addon.isRefreshing
                        addon.copy(enabled = enabled)
                    }
                },
            )
        }
        if (!changed) return
        persist()
        pushToServer()
        if (shouldRefresh) {
            refreshAddon(manifestUrl)
        }
    }

    fun refreshAll() {
        _uiState.value.addons.filter { it.enabled }.distinctBy { it.manifestUrl }.forEach { addon ->
            refreshAddon(
                manifestUrl = addon.manifestUrl,
                forceRefresh = true,
            )
        }
    }

    fun refreshAddon(
        manifestUrl: String,
        forceRefresh: Boolean = false,
    ) {
        val existingJob = activeRefreshJobs[manifestUrl]
        if (existingJob?.isActive == true) return

        markRefreshing(manifestUrl)
        var refreshJob: Job? = null
        refreshJob = scope.launch {
            try {
                val result = runCatching {
                    val payload = fetchAddonResponseText(
                        url = manifestUrl,
                        forceRefresh = forceRefresh,
                    )
                    AddonManifestParser.parse(
                        manifestUrl = manifestUrl,
                        payload = payload,
                    )
                }

                _uiState.update { current ->
                    current.copy(
                        addons = current.addons.map { addon ->
                            if (addon.manifestUrl != manifestUrl) {
                                addon
                            } else {
                                result.fold(
                                    onSuccess = { manifest ->
                                        addon.copy(
                                            manifest = manifest,
                                            isRefreshing = false,
                                            errorMessage = null,
                                        )
                                    },
                                    onFailure = { error ->
                                        addon.copy(
                                            isRefreshing = false,
                                            errorMessage = error.message ?: getString(Res.string.addon_load_manifest_failed),
                                        )
                                    },
                                )
                            }
                        },
                    )
                }
                if (result.isSuccess) applyOnlyTivioRule()
            } finally {
                if (activeRefreshJobs[manifestUrl] === refreshJob) {
                    activeRefreshJobs.remove(manifestUrl)
                }
            }
        }
        activeRefreshJobs[manifestUrl] = refreshJob
    }

    /**
     * Fetches one manifest for [refreshManifestsSilently]: no `isRefreshing`, no error on failure, and
     * the state changes only when the manifest differs (or there was none / an error before).
     */
    private fun refreshSingleManifestSilently(manifestUrl: String) {
        val existingJob = activeRefreshJobs[manifestUrl]
        if (existingJob?.isActive == true) return

        var refreshJob: Job? = null
        refreshJob = scope.launch {
            try {
                val manifest = try {
                    AddonManifestParser.parse(
                        manifestUrl = manifestUrl,
                        payload = fetchAddonResponseText(url = manifestUrl, forceRefresh = true),
                    )
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Throwable) {
                    log.w { "refreshManifestsSilently() — kept previous manifest: ${error::class.simpleName}" }
                    null
                }
                if (manifest != null) {
                    _uiState.update { current ->
                        val updated = current.addons.map { addon ->
                            if (
                                addon.manifestUrl != manifestUrl ||
                                (addon.manifest == manifest && addon.errorMessage == null && !addon.isRefreshing)
                            ) {
                                addon
                            } else {
                                addon.copy(manifest = manifest, isRefreshing = false, errorMessage = null)
                            }
                        }
                        if (updated == current.addons) current else current.copy(addons = updated)
                    }
                    applyOnlyTivioRule()
                }
            } finally {
                if (activeRefreshJobs[manifestUrl] === refreshJob) {
                    activeRefreshJobs.remove(manifestUrl)
                }
            }
        }
        activeRefreshJobs[manifestUrl] = refreshJob
    }

    /**
     * Once a Tivio manifest reports `only_tivio`, drops local leftovers of other add-ons (the server
     * already removed them; nothing is pushed) and keeps the Tivio add-on enabled.
     */
    private fun applyOnlyTivioRule() {
        rememberOnlyTivio()
        var changed = false
        _uiState.update { current ->
            val pruned = current.addons.withOnlyTivioRuleApplied(configuredTivioAddonOrigin())
            if (pruned == current.addons) {
                current
            } else {
                changed = true
                current.copy(addons = pruned)
            }
        }
        if (changed) {
            log.i { "applyOnlyTivioRule() — dropped local add-ons not allowed by the Tivio server" }
            persist()
        }
    }

    /** "Only Tivio" right now, read synchronously (the [isOnlyTivio] flow may lag a dispatch). */
    private fun isOnlyTivioNow(): Boolean {
        val addons = _uiState.value.addons
        val trustAnchor = configuredTivioAddonOrigin()
        return isOnlyTivioAddonList(addons, trustAnchor) || addons.tivioRequiresOnlyTivio(trustAnchor)
    }

    /** [isAddonInstallBlockedFor] with the current list and this profile's last known `only_tivio`. */
    private fun isInstallBlockedNow(): Boolean =
        isAddonInstallBlockedFor(
            addons = _uiState.value.addons,
            lastKnownOnlyTivio = lastKnownOnlyTivioByProfile.value[currentProfileId],
            backendUrl = configuredTivioAddonOrigin(),
        )

    /** Records what the loaded trusted Tivio manifest of the current profile says about `only_tivio`. */
    private fun rememberOnlyTivio() {
        val onlyTivio = _uiState.value.addons.loadedTivioOnlyTivio(configuredTivioAddonOrigin()) ?: return
        val profileId = currentProfileId
        lastKnownOnlyTivioByProfile.update { current ->
            if (current[profileId] == onlyTivio) current else current + (profileId to onlyTivio)
        }
    }

    /**
     * [isAddonProvisioningPlausible] for [profileId]. `only_tivio` is an account-wide switch, so a
     * profile without its own value (a new one has no manifest yet) uses what any other profile of
     * this session reported.
     */
    private fun isProvisioningPlausibleNow(profileId: Int): Boolean {
        val known = lastKnownOnlyTivioByProfile.value
        val lastKnownOnlyTivio = known[profileId] ?: known.values.takeIf { it.isNotEmpty() }?.any { it }
        val createdAt = ProfileRepository.state.value.profiles
            .firstOrNull { it.profileIndex == profileId }
            ?.createdAt
            ?.takeIf { it.isNotBlank() }
            ?.let { value -> runCatching { Instant.parse(value).toEpochMilliseconds() }.getOrNull() }
        return isAddonProvisioningPlausible(
            lastKnownOnlyTivio = lastKnownOnlyTivio,
            profileCreatedAtEpochMs = createdAt,
            nowEpochMs = Clock.System.now().toEpochMilliseconds(),
        )
    }

    private fun isAwaitingProvisioningNow(): Boolean =
        isAwaitingAddonProvisioning(
            eligible = provisioningEligible.value,
            addons = _uiState.value.addons,
            plausible = provisioningPlausible.value,
        )

    /**
     * Starts (or with [restart], restarts) the re-pull of an empty add-on list: every
     * [ADDON_PROVISIONING_POLL_INTERVAL_MS] for at most [ADDON_PROVISIONING_POLL_WINDOW_MS]; the first
     * pull runs at once when [immediate]. Stops as soon as the list is not empty or the profile changes.
     * A restart leaves a running poll alone unless [ignoreRunning] is set.
     */
    private fun ensureProvisioningPoll(
        restart: Boolean,
        immediate: Boolean,
        ignoreRunning: Boolean = false,
    ) {
        if (!isAwaitingProvisioningNow()) {
            stopProvisioningPoll()
            return
        }
        val running = provisioningPollJob?.isActive == true
        if (running && !(restart && ignoreRunning)) return
        provisioningPollJob?.cancel()
        val profileId = currentProfileId
        _provisioningPolling.value = true
        val pollJob = scope.launch(start = CoroutineStart.LAZY) {
            val thisJob = coroutineContext[Job]
            try {
                val started = TimeSource.Monotonic.markNow()
                var first = true
                while (started.elapsedNow().inWholeMilliseconds < ADDON_PROVISIONING_POLL_WINDOW_MS) {
                    if (!(first && immediate)) delay(ADDON_PROVISIONING_POLL_INTERVAL_MS)
                    first = false
                    if (currentProfileId != profileId || !isAwaitingProvisioningNow()) break
                    if (!shouldPushAddonsToServer(AuthRepository.state.value)) break
                    log.d { "provisioning poll — re-pulling empty add-on list" }
                    pullFromServer(profileId)
                    if (!isAwaitingProvisioningNow()) break
                }
            } finally {
                if (provisioningPollJob === thisJob || provisioningPollJob == null) {
                    provisioningPollJob = null
                    _provisioningPolling.value = false
                }
            }
        }
        provisioningPollJob = pollJob
        pollJob.start()
    }

    private fun stopProvisioningPoll() {
        val job = provisioningPollJob
        provisioningPollJob = null
        _provisioningPolling.value = false
        job?.cancel()
    }

    private fun pushToServer() {
        if (isOnlyTivioNow()) {
            log.d { "pushToServer() — skipped: the Tivio server manages this account's add-ons" }
            return
        }
        if (!shouldPushAddonsToServer(AuthRepository.state.value)) {
            log.d { "pushToServer() — skipped: registered authenticated session required" }
            return
        }
        val profileId = currentProfileId
        val addons = _uiState.value.addons
            .distinctBy { it.manifestUrl }
            .mapIndexed { index, addon ->
                AddonPushItem(
                    url = addon.manifestUrl,
                    name = addon.userSetName?.takeIf { it.isNotBlank() } ?: addon.manifest?.name ?: "",
                    enabled = addon.enabled,
                    sortOrder = index,
                )
            }
        pushJobsByProfile[profileId]?.cancel()
        var pushJob: Job? = null
        pushJob = scope.launch {
            try {
                delay(ADDON_PUSH_DEBOUNCE_MS)
                if (!shouldPushAddonsToServer(AuthRepository.state.value)) {
                    log.d { "pushToServer() — cancelled: registered authenticated session no longer active" }
                    return@launch
                }
                log.d { "pushToServer() — profileId=$profileId, pushing ${addons.size} addons" }
                val params = buildJsonObject {
                    put("p_profile_id", profileId)
                    put("p_addons", json.encodeToJsonElement(addons))
                    putSyncOriginClientId()
                }
                SupabaseProvider.client.postgrest.rpc("sync_push_addons", params)
                log.d { "pushToServer() — success" }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                log.e(error) { "pushToServer() — FAILED" }
            } finally {
                if (pushJobsByProfile[profileId] === pushJob) {
                    pushJobsByProfile.remove(profileId)
                }
            }
        }
        pushJobsByProfile[profileId] = pushJob
    }

    private fun markRefreshing(manifestUrl: String) {
        _uiState.update { current ->
            current.copy(
                addons = current.addons.map { addon ->
                    if (addon.manifestUrl == manifestUrl) {
                        addon.copy(
                            isRefreshing = true,
                            errorMessage = null,
                        )
                    } else {
                        addon
                    }
                },
            )
        }
    }

    private fun persist() {
        val addons = _uiState.value.addons
        AddonStorage.saveInstalledAddonUrls(
            currentProfileId,
            dedupeManifestUrls(addons.map { it.manifestUrl }),
        )
        AddonStorage.saveAddonEnabledStates(
            currentProfileId,
            addons.associate { it.manifestUrl to it.enabled },
        )
    }

    private fun loadLocalEnabledStates(): Map<String, Boolean> =
        AddonStorage.loadAddonEnabledStates(currentProfileId)
            .mapKeys { (url, _) -> ensureManifestSuffix(url) }

    private fun cancelActiveRefreshes() {
        activeRefreshJobs.values.forEach(Job::cancel)
        activeRefreshJobs.clear()
    }

    /**
     * Every profile uses its own add-on list. `uses_primary_addons` ("use the add-ons of profile 1")
     * is ignored: the Tivio server stores `false` for every profile and gives each one its own row.
     */
    private fun resolveEffectiveProfileId(profileId: Int): Int = profileId
}

private fun ManagedAddon?.toPendingAddon(
    manifestUrl: String,
    userSetName: String? = null,
    enabled: Boolean? = null,
): ManagedAddon =
    when {
        this == null -> ManagedAddon(
            manifestUrl = manifestUrl,
            isRefreshing = enabled ?: true,
            userSetName = userSetName,
            enabled = enabled ?: true,
        )
        manifest != null -> copy(
            manifestUrl = manifestUrl,
            isRefreshing = false,
            userSetName = userSetName ?: this.userSetName,
            enabled = enabled ?: this.enabled,
        )
        isRefreshing -> copy(
            manifestUrl = manifestUrl,
            userSetName = userSetName ?: this.userSetName,
            enabled = enabled ?: this.enabled,
        )
        else -> copy(
            manifestUrl = manifestUrl,
            isRefreshing = enabled ?: this.enabled,
            errorMessage = null,
            userSetName = userSetName ?: this.userSetName,
            enabled = enabled ?: this.enabled,
        )
    }

private fun dedupeManifestUrls(urls: List<String>): List<String> =
    urls.map(::ensureManifestSuffix).distinct()

private fun ensureManifestSuffix(url: String): String {
    val path = url.substringBefore("?").trimEnd('/')
    val query = url.substringAfter("?", "")
    val withSuffix = if (path.endsWith("/manifest.json")) path else "$path/manifest.json"
    return if (query.isEmpty()) withSuffix else "$withSuffix?$query"
}

private fun normalizeManifestUrl(rawUrl: String): String {
    val trimmed = rawUrl.trim()
    require(trimmed.isNotEmpty()) { runBlocking { getString(Res.string.addons_error_enter_url) } }

    val normalizedScheme = when {
        trimmed.startsWith("http://") || trimmed.startsWith("https://") -> trimmed
        trimmed.startsWith("stremio://") -> "https://${trimmed.removePrefix("stremio://")}"
        else -> "https://$trimmed"
    }

    val withoutFragment = normalizedScheme.substringBefore("#")
    val query = withoutFragment.substringAfter("?", "")
    val path = withoutFragment.substringBefore("?").trimEnd('/')
    val manifestPath = if (path.endsWith("/manifest.json")) {
        path
    } else {
        "$path/manifest.json"
    }

    return if (query.isEmpty()) manifestPath else "$manifestPath?$query"
}
