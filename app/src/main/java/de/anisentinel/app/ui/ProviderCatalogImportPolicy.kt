package de.anisentinel.app.ui

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import de.anisentinel.app.data.local.EpisodeReleaseEntity
import de.anisentinel.app.data.local.ProviderSeasonMappingEntity

/** A second provider signal arriving during an import remains queued for another pass. */
internal class ProviderCatalogImportCoordinator(
    scope: CoroutineScope,
    dispatcher: CoroutineDispatcher,
    private val importPending: suspend () -> Unit
) {
    private val requests = Channel<Unit>(Channel.CONFLATED)

    init {
        scope.launch(dispatcher) {
            for (request in requests) {
                try { importPending() }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { /* Keep the worker alive for the next Room or refresh signal. */ }
            }
        }
    }

    fun request() { requests.trySend(Unit) }
}

/** A failed provider lookup is retried after a bounded delay, also across detail-page reopenings. */
internal object ProviderCatalogImportPolicy {
    private const val FAILURE_RETRY_SECONDS = 30 * 60L
    private const val FRESH_CATALOG_SECONDS = 6 * 60 * 60L
    private val failedAt = ConcurrentHashMap<String, Long>()

    fun hasFreshCatalog(lastConfirmedAt: Long?, hasEpisodes: Boolean, now: Long): Boolean =
        hasEpisodes && lastConfirmedAt != null && lastConfirmedAt <= now &&
            now - lastConfirmedAt < FRESH_CATALOG_SECONDS

    fun canAttempt(animeId: String, provider: String, now: Long): Boolean =
        failedAt["$animeId|$provider"]?.let { now - it >= FAILURE_RETRY_SECONDS } ?: true

    fun record(animeId: String, provider: String, now: Long, success: Boolean) {
        val key = "$animeId|$provider"
        if (success) failedAt.remove(key) else failedAt[key] = now
    }

    fun clear(animeId: String) {
        failedAt.keys.removeIf { it.startsWith("$animeId|") }
    }
}

internal enum class ProviderCatalogStatus {
    PROVIDER_REFERENCE_MISSING,
    PROVIDER_CATALOG_NOT_STARTED,
    PROVIDER_CATALOG_LOADING,
    PROVIDER_CATALOG_FAILED,
    PROVIDER_CATALOG_UNSUPPORTED,
    PROVIDER_EPISODE_PROBE_READY,
    PROVIDER_MAPPING_MISSING,
    PROVIDER_CATALOG_AVAILABLE
}

/** Catalogue state is independent of title-level provider confirmation. */
internal object ProviderCatalogStatusPolicy {
    fun resolve(
        provider: String,
        confirmedProviders: List<String>,
        mappings: List<ProviderSeasonMappingEntity>,
        releases: List<EpisodeReleaseEntity>,
        runningProvider: String?,
        failedProviders: Set<String>
    ): ProviderCatalogStatus {
        val id = de.anisentinel.app.domain.provider.ProviderVisibilityPolicy.canonicalId(provider)
            ?: return ProviderCatalogStatus.PROVIDER_REFERENCE_MISSING
        if (confirmedProviders.none {
                de.anisentinel.app.domain.provider.ProviderVisibilityPolicy.canonicalId(it) == id
            }) return ProviderCatalogStatus.PROVIDER_REFERENCE_MISSING
        if (releases.any {
                it.isHistoricalImport &&
                    it.episodeNumber != null &&
                    de.anisentinel.app.domain.provider.ProviderVisibilityPolicy.canonicalId(it.provider.orEmpty()) == id
            }) return ProviderCatalogStatus.PROVIDER_CATALOG_AVAILABLE
        if (de.anisentinel.app.domain.provider.ProviderVisibilityPolicy.canonicalId(runningProvider.orEmpty()) == id)
            return ProviderCatalogStatus.PROVIDER_CATALOG_LOADING
        if (provider in failedProviders) return ProviderCatalogStatus.PROVIDER_CATALOG_FAILED
        if (ProviderPreferenceUiPolicy.episodeProbeSupported(provider))
            return ProviderCatalogStatus.PROVIDER_EPISODE_PROBE_READY
        if (id == "adn" && mappings.none {
                it.region.equals("DE", true) &&
                    de.anisentinel.app.domain.provider.ProviderVisibilityPolicy.canonicalId(it.provider) == id
            }) return ProviderCatalogStatus.PROVIDER_MAPPING_MISSING
        return ProviderCatalogStatus.PROVIDER_CATALOG_NOT_STARTED
    }
}
