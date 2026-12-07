package de.anisentinel.app.ui

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import de.anisentinel.app.AniSentinelApplication
import de.anisentinel.app.data.local.AnimeEntity
import de.anisentinel.app.data.local.FavoriteEntity
import de.anisentinel.app.data.local.ProviderAvailabilityEntity
import de.anisentinel.app.data.local.ProviderReferenceEntity
import de.anisentinel.app.data.local.EpisodeProviderAvailabilityEntity
import de.anisentinel.app.data.local.ScheduledReleaseNotificationEntity
import de.anisentinel.app.data.local.JustWatchOfferEntity
import de.anisentinel.app.data.provider.ConfirmedProviderTruth
import de.anisentinel.app.data.local.ReleasePostponementEntity
import de.anisentinel.app.domain.provider.ProviderCheckRequest
import de.anisentinel.app.data.anilist.toDomain
import de.anisentinel.app.domain.model.Anime
import de.anisentinel.app.domain.model.LanguagePreference
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant

data class DetailUiState(
    val anime: Anime? = null,
    val loading: Boolean = true,
    val notFound: Boolean = false,
    val favorite: Boolean? = null,
    val language: LanguagePreference = LanguagePreference.BOTH,
    val watchProfileId: String = "balanced",
    val providerReference: ProviderReferenceEntity? = null,
    val providerReferences: List<ProviderReferenceEntity> = emptyList(),
    val confirmedProviders: List<String> = emptyList(),
    val providerAvailability: ProviderAvailabilityEntity? = null,
    val providerChecking: Boolean = false,
    val scheduledRelease: ScheduledReleaseNotificationEntity? = null,
    val latestEpisodeCheck: EpisodeProviderAvailabilityEntity? = null,
    val episodeChecks: List<EpisodeProviderAvailabilityEntity> = emptyList(),
    val justWatchOffers: List<JustWatchOfferEntity> = emptyList()
    ,val providerMetadataIdentities: List<de.anisentinel.app.data.local.ProviderMetadataIdentityEntity> = emptyList()
    ,val releases: List<de.anisentinel.app.data.local.EpisodeReleaseEntity> = emptyList()
    ,val historyImportRunning: Boolean = false
    ,val catalogImportRunningProvider: String? = null
    ,val catalogImportFailedProviders: Set<String> = emptySet()
    ,val historyImportResult: String? = null
    ,val appleTvImportResult: String? = null
    ,val adnHistoryDiagnostics: de.anisentinel.app.data.provider.AdnHistoryDiagnostics? = null
    ,val postponements: List<ReleasePostponementEntity> = emptyList()
    ,val justWatchMetadata: de.anisentinel.app.data.local.JustWatchCatalogTitleEntity? = null
    ,val justWatchGenreLabels: Map<String, String> = emptyMap()
    ,val metadataRefreshing: Boolean = false
    ,val metadataRefreshError: String? = null
    ,val canonicalSeasons: List<de.anisentinel.app.data.local.AnimeSeasonEntity> = emptyList()
    ,val providerSeasonMappings: List<de.anisentinel.app.data.local.ProviderSeasonMappingEntity> = emptyList()
    ,val providerPreferences: List<de.anisentinel.app.data.local.ProviderPreferenceEntity> = emptyList()
)

class DetailViewModel(
    application: Application,
    savedStateHandle: SavedStateHandle
) : AndroidViewModel(application) {
    private val animeId: String = savedStateHandle["animeId"] ?: "skyward"
    private val container = (application as AniSentinelApplication).container
    private var anime: Anime? = null
    private var animeEntity: AnimeEntity? = null
    private val providerImportCoordinator = ProviderCatalogImportCoordinator(
        viewModelScope, Dispatchers.IO, ::maybeImportProviderCatalogs
    )
    private val historyImportMutex = Mutex()
    private var historicalSeasonMappingsReconciled = false
    private val _state = MutableStateFlow(
        DetailUiState(anime = anime, loading = anime == null)
    )
    val state: StateFlow<DetailUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            val cached = container.database.aniSentinelDao().anime(animeId)
            if (cached != null) {
                animeEntity = cached
                anime = cached.toDomain()
                _state.value = _state.value.copy(anime = anime, loading = false)
                refreshJustWatchMetadata()
            } else {
                _state.value = _state.value.copy(loading = false, notFound = true)
                return@launch
            }
            container.favoritesRepository.observeFavorite(animeId).collect { favorite ->
                _state.value = _state.value.copy(
                    favorite = favorite?.enabled ?: false,
                    language = favorite?.languagePreference
                        ?.let { runCatching { LanguagePreference.valueOf(it) }.getOrNull() }
                        ?: _state.value.language,
                    watchProfileId = favorite?.monitoringProfileId
                        ?: _state.value.watchProfileId
                )
            }
        }
        viewModelScope.launch {
            container.database.aniSentinelDao().observeJustWatchCatalogTitleForAnime(animeId).collect { row ->
                _state.value = _state.value.copy(justWatchMetadata = row)
            }
        }
        viewModelScope.launch {
            container.database.aniSentinelDao().observeJustWatchGenres().collect { rows ->
                _state.value = _state.value.copy(justWatchGenreLabels = rows.associate { it.genreId to it.label })
            }
        }
        viewModelScope.launch {
            container.database.aniSentinelDao().observeActivePostponementsForAnime(animeId).collect { rows ->
                _state.value = _state.value.copy(postponements = rows)
            }
        }
        viewModelScope.launch {
            container.database.aniSentinelDao().observeAnimeSeasons(animeId).collect { rows ->
                _state.value = _state.value.copy(canonicalSeasons = rows)
            }
        }
        viewModelScope.launch {
            container.database.aniSentinelDao().observeProviderSeasonMappings(animeId).collect { rows ->
                _state.value = _state.value.copy(providerSeasonMappings = rows)
                requestProviderImports()
            }
        }
        viewModelScope.launch {
            container.database.aniSentinelDao().observeProviderPreferences(animeId).collect { rows ->
                _state.value = _state.value.copy(providerPreferences = rows)
            }
        }
        viewModelScope.launch {
            container.database.aniSentinelDao().observeProviderMetadataIdentities(animeId).collect { rows ->
                _state.value = _state.value.copy(providerMetadataIdentities = rows)
                requestProviderImports()
            }
        }
        viewModelScope.launch {
            container.database.aniSentinelDao().observeEpisodeReleasesForAnime(animeId).collect { rows ->
                _state.value = _state.value.copy(releases = rows)
                if (!historicalSeasonMappingsReconciled) {
                    historicalSeasonMappingsReconciled = true
                    reconcileHistoricalSeasonMappings(rows)
                }
            }
        }
        viewModelScope.launch {
            container.database.aniSentinelDao().observeProviderReferences(animeId).collect {
                _state.value = _state.value.copy(
                    providerReference = it.firstOrNull(),
                    providerReferences = it
                )
                requestProviderImports()
            }
        }
        viewModelScope.launch {
            container.database.aniSentinelDao().observeConfirmedProviderEvidence().collect { evidence ->
                _state.value = _state.value.copy(
                    confirmedProviders = ConfirmedProviderTruth.namesForAnime(evidence, animeId)
                )
                requestProviderImports()
            }
        }
        viewModelScope.launch {
            container.database.aniSentinelDao().observeProviderAvailability(animeId).collect {
                _state.value = _state.value.copy(providerAvailability = it.firstOrNull())
            }
        }
        viewModelScope.launch {
            container.database.aniSentinelDao().observeScheduledReleaseNotifications().collect { rows ->
                _state.value = _state.value.copy(scheduledRelease = rows.firstOrNull { it.animeId == animeId })
            }
        }
        viewModelScope.launch {
            container.database.aniSentinelDao().observeEpisodeProviderAvailabilityForAnime(animeId).collect { rows ->
                _state.value = _state.value.copy(
                    latestEpisodeCheck = rows.maxWithOrNull(
                        compareBy<de.anisentinel.app.data.local.EpisodeProviderAvailabilityEntity> {
                            when {
                                it.status.startsWith("AVAILABLE_") -> 3
                                it.status == "NOT_AVAILABLE_YET" -> 2
                                it.status == "CHECK_FAILED" -> 0
                                else -> 1
                            }
                        }.thenBy { it.lastCheckedAt }
                    ),
                    episodeChecks = rows
                )
            }
        }
        viewModelScope.launch {
            container.database.aniSentinelDao().observeJustWatchOffersForAnime(animeId).collect { rows ->
                _state.value = _state.value.copy(justWatchOffers = rows)
                requestProviderImports()
            }
        }
        viewModelScope.launch {
            container.settingsRepository.settings.collect {
                _state.value = _state.value.copy(watchProfileId = it.watchProfileId)
            }
        }
    }

    private suspend fun reconcileHistoricalSeasonMappings(
        releases: List<de.anisentinel.app.data.local.EpisodeReleaseEntity>
    ) {
        val confirmed = releases.filter {
            it.isHistoricalImport && !it.provider.isNullOrBlank() &&
                !it.provider.equals("AKIBA PASS", true) && !it.provider.equals("Apple TV", true) &&
                // Structured Crunchyroll imports already carry the exact catalogue and
                // provider-season IDs. Re-inferring them from a release's canonical
                // season can create a false mapping to a different Conan catalogue.
                !it.sourceReleaseId.startsWith("crunchyroll-history:") &&
                it.metadataSource != "ANIWORLD_CALENDAR" &&
                (!it.providerUrl.isNullOrBlank() || !it.sourceUrl.isNullOrBlank())
        }.groupBy { release ->
            val provider = when {
                release.provider.equals("ADN", true) ||
                    release.provider.orEmpty().contains("Animation Digital Network", true) -> "ADN"
                release.provider.orEmpty().contains("Crunchyroll", true) -> "Crunchyroll"
                else -> release.provider.orEmpty()
            }
            (release.seasonNumber ?: 1) to provider
        }
        val dao = container.database.aniSentinelDao()
        confirmed.forEach { (key, rows) ->
            val (seasonNumber, provider) = key
            if (seasonNumber <= 0 || provider.isBlank()) return@forEach
            val evidence = rows.maxByOrNull { it.fetchedAt } ?: return@forEach
            val providerSeriesId = when (provider) {
                "ADN" -> Regex("/show/([A-Za-z0-9_-]+)")
                    .find(evidence.sourceUrl.orEmpty())?.groupValues?.getOrNull(1)
                "Crunchyroll" -> de.anisentinel.app.data.provider.CrunchyrollPublicWebAdapter
                    .crunchyrollSeriesId(evidence.sourceUrl.orEmpty())
                else -> null
            }
            dao.upsertAnimeSeason(
                de.anisentinel.app.data.local.AnimeSeasonEntity(
                    animeId, seasonNumber, evidence.metadataSource, evidence.fetchedAt
                )
            )
            dao.upsertProviderSeasonMapping(
                de.anisentinel.app.data.local.ProviderSeasonMappingEntity(
                    animeId = animeId,
                    canonicalSeasonNumber = seasonNumber,
                    provider = provider,
                    providerSeasonNumber = seasonNumber,
                    providerSeriesId = providerSeriesId,
                    providerSeasonId = null,
                    providerSeriesUrl = evidence.sourceUrl,
                    region = "DE",
                    available = true,
                    lastConfirmedAt = evidence.fetchedAt
                )
            )
        }
    }

    fun refreshJustWatchMetadata() {
        if (_state.value.metadataRefreshing) return
        _state.value = _state.value.copy(metadataRefreshing = true, metadataRefreshError = null)
        viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    val dao = container.database.aniSentinelDao()
                    val cached = dao.justWatchCatalogTitleForAnime(animeId)
                    if (cached != null && cached.source ==
                        de.anisentinel.app.data.provider.JustWatchCatalogRepository.FULL_PROVIDER_SOURCE &&
                        cached.providers.isNotBlank() &&
                        Instant.now().epochSecond - cached.fetchedAt < 6 * 60 * 60 &&
                        dao.providerReferences(animeId).any { it.source.contains("JUSTWATCH", true) }) null
                    else container.justWatchCatalogRepository.backfillMetadata(animeId)
                }
                _state.value = _state.value.copy(
                    metadataRefreshError = (result as? de.anisentinel.app.domain.provider.JustWatchCatalogResult.Failed)?.code
                )
            } finally {
                _state.value = _state.value.copy(metadataRefreshing = false)
                requestProviderImports()
            }
        }
    }

    fun diagnoseHistoricalEpisode(releaseId: String) {
        if (_state.value.providerChecking) return
        viewModelScope.launch {
            _state.value = _state.value.copy(providerChecking = true)
            try { container.providerPipelineRepository.diagnoseHistoricalEpisode(releaseId) }
            finally { _state.value = _state.value.copy(providerChecking = false) }
        }
    }

    fun refreshVisibleData() {
        if (_state.value.providerChecking || _state.value.metadataRefreshing) return
        viewModelScope.launch {
            _state.value = _state.value.copy(
                providerChecking = true,
                metadataRefreshing = true,
                metadataRefreshError = null
            )
            try {
                val metadata = container.justWatchCatalogRepository.backfillMetadata(animeId)
                val availableIds = _state.value.episodeChecks
                    .filter { it.status.startsWith("AVAILABLE") }
                    .mapTo(mutableSetOf()) { it.releaseId }
                val now = java.time.Instant.now().epochSecond
                _state.value.releases
                    .filter { release ->
                        release.sourceReleaseId !in availableIds &&
                            (release.expectedAt ?: Long.MAX_VALUE) <= now
                    }
                    .sortedByDescending { it.expectedAt ?: Long.MIN_VALUE }
                    .take(2)
                    .forEach { release ->
                        container.providerPipelineRepository.checkEpisode(release.sourceReleaseId)
                    }
                _state.value = _state.value.copy(
                    metadataRefreshError = (metadata as? de.anisentinel.app.domain.provider.JustWatchCatalogResult.Failed)?.code
                )
                ProviderCatalogImportPolicy.clear(animeId)
            } finally {
                _state.value = _state.value.copy(providerChecking = false, metadataRefreshing = false)
                requestProviderImports()
            }
        }
    }

    fun refreshSeasonAvailability(seasonNumber: Int) {
        if (_state.value.providerChecking) return
        viewModelScope.launch {
            _state.value = _state.value.copy(providerChecking = true)
            try {
                val now = java.time.Instant.now().epochSecond
                _state.value.releases
                    .filterNot { it.isHistoricalImport || it.sourceReleaseId.startsWith("adn-history:") }
                    .filter { (it.seasonNumber ?: 1) == seasonNumber && (it.expectedAt ?: Long.MAX_VALUE) <= now }
                    .maxByOrNull { it.expectedAt ?: Long.MIN_VALUE }
                    ?.let { container.providerPipelineRepository.checkEpisode(it.sourceReleaseId) }
            } finally {
                _state.value = _state.value.copy(providerChecking = false)
            }
        }
    }

    fun importCrunchyrollHistory(seriesUrl: String) {
        viewModelScope.launch {
            historyImportMutex.withLock {
            _state.value = _state.value.copy(historyImportRunning = true, historyImportResult = null)
            try {
                val currentAnime = anime
                val result = if (currentAnime != null) {
                    container.crunchyrollHistoricalReleaseImporter.importFromProviderUrl(
                        animeId, currentAnime.title, seriesUrl, titleAliases = verifiedCatalogAliases()
                    )
                } else de.anisentinel.app.data.provider.HistoricalImportResult.Failed("ANIME_NOT_LOADED")
                _state.value = _state.value.copy(historyImportResult = when (result) {
                    is de.anisentinel.app.data.provider.HistoricalImportResult.Success ->
                        "OK:${result.parsed}:${result.inserted}:${result.enriched}"
                    is de.anisentinel.app.data.provider.HistoricalImportResult.Failed ->
                        "ERROR:${result.code}"
                })
            } finally { _state.value = _state.value.copy(historyImportRunning = false) }
            }
        }
    }

    fun checkReleaseAvailability(releaseId: String) {
        if (_state.value.providerChecking) return
        viewModelScope.launch {
            _state.value = _state.value.copy(providerChecking = true)
            try {
                container.providerPipelineRepository.checkEpisode(releaseId)
            } finally {
                _state.value = _state.value.copy(providerChecking = false)
            }
        }
    }

    fun diagnoseAndImportAdnHistory(showId: String) {
        viewModelScope.launch {
            historyImportMutex.withLock {
            _state.value = _state.value.copy(historyImportRunning = true, adnHistoryDiagnostics = null)
            try {
                val result = container.adnHistoricalReleaseImporter.diagnoseAndImport(animeId, showId)
                _state.value = _state.value.copy(adnHistoryDiagnostics = result)
            } finally { _state.value = _state.value.copy(historyImportRunning = false) }
            }
        }
    }

    fun toggleFavorite() {
        if (anime == null) return
        val previous = _state.value.favorite ?: return
        val enabled = !previous
        _state.value = _state.value.copy(favorite = enabled)
        viewModelScope.launch {
            runCatching {
                container.favoritesRepository.setFavoriteEnabled(
                    animeId = animeId,
                    enabled = enabled,
                    languagePreference = _state.value.language.name,
                    monitoringProfileId = _state.value.watchProfileId
                )
            }.onFailure {
                _state.value = _state.value.copy(favorite = previous)
            }
        }
    }

    fun checkProviderNow() {
        val currentAnime = anime ?: return
        val reference = _state.value.providerReferences.firstOrNull {
            it.provider.equals("Crunchyroll", true) && it.providerMarket == "DE"
        } ?: return
        if (_state.value.providerChecking) return
        val releaseDate = currentAnime.expectedReleaseAt
            ?.atZone(java.time.ZoneId.systemDefault())?.toLocalDate() ?: return
        _state.value = _state.value.copy(providerChecking = true)
        viewModelScope.launch {
            container.providerAvailabilityRepository.checkCrunchyroll(
                ProviderCheckRequest(
                    animeId, currentAnime.title, currentAnime.nextEpisodeNumber,
                    releaseDate, reference.seriesUrl
                )
            )
            _state.value = _state.value.copy(providerChecking = false)
        }
    }

    fun setLanguage(language: LanguagePreference) {
        _state.value = _state.value.copy(language = language)
        updateFavoritePreferences()
    }

    fun setProviderPreference(seasonNumber: Int, provider: String) {
        val isMapped = _state.value.providerSeasonMappings.any { mapping ->
            mapping.region == "DE" && mapping.available &&
                ProviderPreferenceUiPolicy.canonicalName(mapping.provider).equals(provider, ignoreCase = true) &&
                (seasonNumber == 0 || mapping.canonicalSeasonNumber == seasonNumber)
        }
        val confirmed = _state.value.confirmedProviders.any {
            de.anisentinel.app.domain.provider.ProviderVisibilityPolicy.canonicalId(it) ==
                de.anisentinel.app.domain.provider.ProviderVisibilityPolicy.canonicalId(provider)
        }
        if (!isMapped && (seasonNumber != 0 || !confirmed)) return
        viewModelScope.launch {
            container.database.aniSentinelDao().upsertProviderPreference(
                de.anisentinel.app.data.local.ProviderPreferenceEntity(
                    animeId, seasonNumber, provider, java.time.Instant.now().epochSecond
                )
            )
        }
    }

    private suspend fun verifiedCatalogAliases(): Set<String> {
        val dao = container.database.aniSentinelDao()
        return (dao.justWatchMatches(animeId).filter { it.status == "MATCHED" }.map { it.title } +
            listOfNotNull(
                dao.justWatchCatalogTitleForAnime(animeId)?.title,
                animeEntity?.titleGerman,
                animeEntity?.titleEnglish,
                animeEntity?.titleRomaji,
                animeEntity?.titleNative
            )).filter(String::isNotBlank).toSet()
    }

    private fun requestProviderImports() { providerImportCoordinator.request() }

    /** One IO worker consumes conflated requests; an import cannot consume another provider's trigger. */
    private suspend fun maybeImportProviderCatalogs() {
        val row = animeEntity ?: return
        if (_state.value.metadataRefreshing) return
        val dao = container.database.aniSentinelDao()
        // Film storefront pages are navigation targets, not season/episode catalogues.
        if (dao.justWatchCatalogTitleForAnime(animeId)?.contentType.equals("MOVIE", ignoreCase = true)) return
        val references = dao.providerReferences(animeId)
        val identities = dao.providerMetadataIdentities(animeId)
        val offers = _state.value.justWatchOffers
        val aliases = verifiedCatalogAliases() + listOfNotNull(
            row.titleGerman, row.titleEnglish, row.titleRomaji, row.titleNative
        )
        val now = Instant.now().epochSecond

        suspend fun runImport(provider: String, action: suspend () -> Boolean) {
            if (!ProviderCatalogImportPolicy.canAttempt(animeId, provider, Instant.now().epochSecond)) return
            historyImportMutex.withLock {
                _state.value = _state.value.copy(
                    historyImportRunning = true,
                    catalogImportRunningProvider = provider,
                    catalogImportFailedProviders = _state.value.catalogImportFailedProviders - provider
                )
                val success = try { action() }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (error: Exception) {
                    Log.w("AniSentinel-CatalogImport", "provider=$provider exception=${error::class.simpleName}")
                    false
                }
                finally {
                    _state.value = _state.value.copy(
                        historyImportRunning = false,
                        catalogImportRunningProvider = null
                    )
                }
                _state.value = _state.value.copy(
                    catalogImportFailedProviders = if (success) _state.value.catalogImportFailedProviders - provider
                        else _state.value.catalogImportFailedProviders + provider
                )
                ProviderCatalogImportPolicy.record(animeId, provider, Instant.now().epochSecond, success)
            }
        }

        val crunchyrollMappings = dao.providerMappingsForAnimeProvider(animeId, "Crunchyroll")
        val historical = dao.episodeReleasesForAnime(animeId).filter { it.isHistoricalImport }
        val crunchyrollConfirmed = references.any {
            it.provider.equals("Crunchyroll", true) && it.providerMarket == "DE"
        } || offers.any { it.providerName.equals("Crunchyroll", true) } ||
            identities.any { it.provider.contains("CRUNCHYROLL", true) && it.providerMarket == "DE" } ||
            crunchyrollMappings.any { it.available && it.region == "DE" }
        if (crunchyrollConfirmed && !ProviderCatalogImportPolicy.hasFreshCatalog(
                crunchyrollMappings.minOfOrNull { it.lastConfirmedAt },
                historical.any { it.provider.equals("Crunchyroll", true) }, now
            )) {
            runImport("Crunchyroll") {
                Log.i("AniSentinel-CatalogImport", "provider=Crunchyroll attempt")
                val url = references.firstOrNull {
                    it.provider.contains("Crunchyroll", true) && !it.provider.contains("Amazon", true) &&
                        !it.seriesUrl.isNullOrBlank()
                }?.seriesUrl ?: identities.firstOrNull {
                    it.provider.contains("CRUNCHYROLL", true) && !it.sourceUrl.isNullOrBlank()
                }?.sourceUrl ?: offers.firstOrNull {
                    it.providerName.equals("Crunchyroll", true) && !it.offerUrl.isNullOrBlank()
                }?.offerUrl
                val importer = container.crunchyrollHistoricalReleaseImporter
                val direct = url?.let {
                    importer.importFromProviderUrl(animeId, row.titleGerman, it, titleAliases = aliases)
                }
                val result = if (direct is de.anisentinel.app.data.provider.HistoricalImportResult.Success) direct
                else importer.importByTitle(animeId, row.titleGerman, titleAliases = aliases)
                if (result is de.anisentinel.app.data.provider.HistoricalImportResult.Failed) {
                    val directCode = (direct as? de.anisentinel.app.data.provider.HistoricalImportResult.Failed)?.code
                    Log.w("AniSentinel-CatalogImport", "provider=Crunchyroll code=${result.code.take(100)} direct=${directCode?.take(100)}")
                }
                _state.value = _state.value.copy(historyImportResult = when (result) {
                    is de.anisentinel.app.data.provider.HistoricalImportResult.Success ->
                        "OK:${result.parsed}:${result.inserted}:${result.enriched}"
                    is de.anisentinel.app.data.provider.HistoricalImportResult.Failed -> "ERROR:${result.code}"
                })
                if (result is de.anisentinel.app.data.provider.HistoricalImportResult.Success) {
                    val confirmedUrl = dao.providerMappingsForAnimeProvider(animeId, "Crunchyroll")
                        .firstNotNullOfOrNull { it.providerSeriesUrl }
                    if (confirmedUrl != null && references.none {
                            it.provider.equals("Crunchyroll", true) && !it.seriesUrl.isNullOrBlank()
                        }) {
                        dao.upsertProviderReference(ProviderReferenceEntity(
                            animeId, "Crunchyroll", confirmedUrl, "CRUNCHYROLL_ANONYMOUS_CATALOG",
                            confirmedUrl, now, "DE"
                        ))
                    }
                }
                result is de.anisentinel.app.data.provider.HistoricalImportResult.Success
            }
        }

        val adnReference = references.firstOrNull { it.provider.equals("ADN", true) ||
            it.provider.contains("Animation Digital Network", true) }
        val adnMappings = dao.providerMappingsForAnimeProvider(animeId, "ADN")
        val adnId = identities.firstOrNull { it.provider.startsWith("ADN") }?.seriesId
            ?: adnMappings.firstNotNullOfOrNull { it.providerSeriesId }
            ?: Regex("/(?:show|de/video)/(\\d+)(?:-|/|\\?|$)")
                .find(adnReference?.seriesUrl.orEmpty())?.groupValues?.get(1)
        if (adnId != null && !ProviderCatalogImportPolicy.hasFreshCatalog(
                adnMappings.minOfOrNull { it.lastConfirmedAt },
                historical.any { it.provider.equals("ADN", true) }, now
            )) {
            runImport("ADN") {
                val result = container.adnHistoricalReleaseImporter.diagnoseAndImport(animeId, adnId)
                _state.value = _state.value.copy(adnHistoryDiagnostics = result)
                result.result.startsWith("IMPORTED")
            }
        }

        val akibaMappings = dao.providerMappingsForAnimeProvider(animeId, "AKIBA PASS")
        val akibaConfirmed = references.any { it.provider.contains("akiba", true) } ||
            offers.any { it.providerName.contains("akiba", true) } ||
            identities.any { it.provider.contains("akiba", true) && it.providerMarket == "DE" } ||
            akibaMappings.any { it.available && it.region == "DE" }
        if (akibaConfirmed && !ProviderCatalogImportPolicy.hasFreshCatalog(
                akibaMappings.minOfOrNull { it.lastConfirmedAt },
                historical.any { it.provider.equals("AKIBA PASS", true) }, now
            )) {
            runImport("AKIBA PASS") {
                val result = container.akibaPassCatalogImporter.importByTitle(animeId, aliases)
                _state.value = _state.value.copy(historyImportResult = when (result) {
                    is de.anisentinel.app.data.provider.HistoricalImportResult.Success ->
                        "AKIBA_OK:${result.parsed}:${result.inserted}"
                    is de.anisentinel.app.data.provider.HistoricalImportResult.Failed ->
                        "AKIBA_ERROR:${result.code}"
                })
                result is de.anisentinel.app.data.provider.HistoricalImportResult.Success
            }
        }

        val appleReference = references.firstOrNull {
            de.anisentinel.app.data.provider.AppleTvCatalogImporter.isAppleTvStoreProvider(it.provider) &&
                it.providerMarket == "DE" &&
                de.anisentinel.app.data.provider.AppleTvPublicCatalogParser.isAppleShowUrl(it.seriesUrl.orEmpty())
        }
        val appleMappings = dao.providerMappingsForAnimeProvider(animeId, "Apple TV")
        val officialFallbackUrl = de.anisentinel.app.data.provider.AppleTvOfficialPageRegistry
            .confirmedUrl(animeId, row.titleGerman)
            ?: appleMappings.firstNotNullOfOrNull { mapping ->
                mapping.providerSeriesUrl?.takeIf(
                    de.anisentinel.app.data.provider.AppleTvPublicCatalogParser::isAppleShowUrl
                )
            }
        val appleEpisodes = historical.filter { it.provider.equals("Apple TV", true) }
        val appleNeedsUpgrade = appleEpisodes.any {
            it.metadataSource == "APPLE_TV_PUBLIC_PAGE_PARTIAL" ||
                (it.providerEpisodeDuration?.length ?: 0) > 30
        }
        if ((appleReference != null || officialFallbackUrl != null) &&
            (appleNeedsUpgrade || !ProviderCatalogImportPolicy.hasFreshCatalog(
                appleMappings.minOfOrNull { it.lastConfirmedAt }, appleEpisodes.isNotEmpty(), now
            ))) {
            runImport("Apple TV") {
                val result = if (appleReference != null)
                    container.appleTvCatalogImporter.importFromJustWatch(animeId, aliases)
                else container.appleTvCatalogImporter.importFromOfficialPage(
                    animeId, requireNotNull(officialFallbackUrl), aliases
                )
                _state.value = _state.value.copy(appleTvImportResult = when (result) {
                    is de.anisentinel.app.data.provider.HistoricalImportResult.Success ->
                        "APPLE_TV_OK:${result.inserted}"
                    is de.anisentinel.app.data.provider.HistoricalImportResult.Failed ->
                        "APPLE_TV_ERROR:${result.code}"
                })
                result is de.anisentinel.app.data.provider.HistoricalImportResult.Success
            }
        }

        val disneyReference = references.firstOrNull {
            de.anisentinel.app.domain.provider.ProviderVisibilityPolicy.canonicalId(it.provider) == "disney_plus" &&
                it.providerMarket == "DE" &&
                it.seriesUrl?.startsWith("https://www.disneyplus.com/") == true
        }
        val disneyMappings = dao.providerMappingsForAnimeProvider(animeId, "Disney+")
        if (disneyReference?.seriesUrl != null && !ProviderCatalogImportPolicy.hasFreshCatalog(
                disneyMappings.minOfOrNull { it.lastConfirmedAt },
                historical.any { it.provider.equals("Disney+", true) }, now
            )) {
            runImport("Disney+") {
                val result = container.disneyPlusCatalogImporter.importFromOfficialPage(
                    animeId, disneyReference.seriesUrl, aliases
                )
                if (result is de.anisentinel.app.data.provider.HistoricalImportResult.Failed)
                    Log.w("AniSentinel-CatalogImport", "provider=Disney+ code=${result.code.take(100)}")
                result is de.anisentinel.app.data.provider.HistoricalImportResult.Success
            }
        }

        val netflixReference = references.firstOrNull {
            de.anisentinel.app.domain.provider.ProviderVisibilityPolicy.canonicalId(it.provider) == "netflix" &&
                it.providerMarket == "DE" &&
                it.seriesUrl?.startsWith("https://www.netflix.com/") == true
        }
        val netflixMappings = dao.providerMappingsForAnimeProvider(animeId, "Netflix")
        if (netflixReference?.seriesUrl != null && !ProviderCatalogImportPolicy.hasFreshCatalog(
                netflixMappings.minOfOrNull { it.lastConfirmedAt },
                historical.any { it.provider.equals("Netflix", true) }, now
            )) {
            runImport("Netflix") {
                val result = container.netflixCatalogImporter.importFromOfficialPage(
                    animeId, netflixReference.seriesUrl, aliases
                )
                if (result is de.anisentinel.app.data.provider.HistoricalImportResult.Failed)
                    Log.w("AniSentinel-CatalogImport", "provider=Netflix code=${result.code.take(100)}")
                result is de.anisentinel.app.data.provider.HistoricalImportResult.Success
            }
        }

        val aniverseReference = references.firstOrNull {
            de.anisentinel.app.domain.provider.ProviderVisibilityPolicy.canonicalId(it.provider) == "aniverse" &&
                it.providerMarket == "DE" &&
                (it.seriesUrl?.startsWith("https://watch.amazon.de/") == true ||
                    it.seriesUrl?.startsWith("https://www.primevideo.com/") == true)
        }
        val aniverseMappings = dao.providerMappingsForAnimeProvider(animeId, "ANIVERSE Amazon Channel")
        if (aniverseReference?.seriesUrl != null && !ProviderCatalogImportPolicy.hasFreshCatalog(
                aniverseMappings.minOfOrNull { it.lastConfirmedAt },
                historical.any { it.provider?.contains("ANIVERSE", true) == true }, now
            )) {
            runImport("ANIVERSE") {
                val result = container.aniverseCatalogImporter.importFromOfficialPage(
                    animeId, aniverseReference.seriesUrl, aliases
                )
                if (result is de.anisentinel.app.data.provider.HistoricalImportResult.Failed)
                    Log.w("AniSentinel-CatalogImport", "provider=ANIVERSE code=${result.code.take(100)}")
                result is de.anisentinel.app.data.provider.HistoricalImportResult.Success
            }
        }
    }

    fun importAppleTvOfficialPage(url: String) {
        if (!de.anisentinel.app.data.provider.AppleTvPublicCatalogParser.isAppleShowUrl(url)) {
            _state.value = _state.value.copy(appleTvImportResult = "APPLE_TV_ERROR:APPLE_TV_SHOW_URL_INVALID")
            return
        }
        viewModelScope.launch {
            historyImportMutex.withLock {
            _state.value = _state.value.copy(historyImportRunning = true, appleTvImportResult = null)
            try {
                val result = container.appleTvCatalogImporter.importFromOfficialPage(
                    animeId, url, verifiedCatalogAliases()
                )
                _state.value = _state.value.copy(appleTvImportResult = when (result) {
                    is de.anisentinel.app.data.provider.HistoricalImportResult.Success ->
                        "APPLE_TV_PARTIAL:${result.inserted}"
                    is de.anisentinel.app.data.provider.HistoricalImportResult.Failed ->
                        "APPLE_TV_ERROR:${result.code}"
                })
            } finally {
                _state.value = _state.value.copy(historyImportRunning = false)
            }
            }
        }
    }

    fun clearProviderPreference(seasonNumber: Int) {
        viewModelScope.launch {
            container.database.aniSentinelDao().deleteProviderPreference(animeId, seasonNumber)
        }
    }

    fun cycleWatchProfile() {
        val next = de.anisentinel.app.domain.watcher.AvailabilityWatchStrategy
            .nextProfileId(_state.value.watchProfileId)
        _state.value = _state.value.copy(watchProfileId = next)
        updateFavoritePreferences()
    }

    private fun updateFavoritePreferences() {
        if (_state.value.favorite != true) return
        viewModelScope.launch {
            container.favoritesRepository.updateFavoriteConfiguration(
                animeId = animeId,
                languagePreference = _state.value.language.name,
                monitoringProfileId = _state.value.watchProfileId
            )
        }
    }

    private fun Anime.toEntity() = AnimeEntity(
        id = id,
        anilistId = null,
        anisearchId = null,
        titleGerman = title,
        titleEnglish = null,
        titleRomaji = null,
        titleNative = null,
        description = subtitle,
        coverUrl = coverUrl,
        bannerUrl = null,
        season = null,
        seasonYear = null,
        totalEpisodes = episode,
        updatedAt = System.currentTimeMillis() / 1_000
    )
}
