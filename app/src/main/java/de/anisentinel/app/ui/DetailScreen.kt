package de.anisentinel.app.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.PlaylistPlay
import androidx.compose.material.icons.outlined.Timeline
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilterChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalContext
import de.anisentinel.app.R
import de.anisentinel.app.domain.model.LanguagePreference
import de.anisentinel.app.domain.watcher.ReleaseStatusResolver
import androidx.lifecycle.viewmodel.compose.viewModel

@Composable
private fun ReleaseHistoryCard(
    heading: String,
    release: de.anisentinel.app.data.local.EpisodeReleaseEntity,
    releases: List<de.anisentinel.app.data.local.EpisodeReleaseEntity>,
    checks: List<de.anisentinel.app.data.local.EpisodeProviderAvailabilityEntity>,
    inferred: Boolean = false
) {
    val check = semanticAvailabilityCheck(release, releases, checks)
    val formatter = java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy · HH:mm")
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(heading, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
            Text("S${release.seasonNumber ?: 1} · Folge ${release.episodeNumber ?: 0} · ${localizedReleaseLanguage(release.releaseLanguage)}")
            release.expectedAt?.let {
                val value = java.time.Instant.ofEpochSecond(it).atZone(java.time.ZoneId.systemDefault())
                Text(if (release.releaseTimePrecision == "DATE" ||
                    (value.toLocalTime() == java.time.LocalTime.MIDNIGHT && release.releaseTimePrecision != "EXACT_MIDNIGHT"))
                    value.toLocalDate().format(java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy")) else value.format(formatter))
            }
            if (release.isHistoricalImport) Text(stringResource(R.string.historical_provider_date, release.provider ?: "Provider"), color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (inferred) Text(stringResource(R.string.previous_release_time_inferred), color = MaterialTheme.colorScheme.tertiary)
            Text(localizedReleaseStatus(check?.status ?: release.releaseStatus))
            ReleaseDelayLabel(
                release.expectedAt?.let(java.time.Instant::ofEpochSecond),
                when {
                    release.releaseStatus in listOf("POSTPONED", "RESCHEDULED") -> de.anisentinel.app.domain.model.ReleaseStatus.OFFICIALLY_POSTPONED
                    check?.status?.startsWith("AVAILABLE_") == true -> de.anisentinel.app.domain.model.ReleaseStatus.AVAILABLE
                    check?.status == "NOT_AVAILABLE_YET" -> de.anisentinel.app.domain.model.ReleaseStatus.NOT_AVAILABLE_YET
                    check?.status == "CHECK_FAILED" -> de.anisentinel.app.domain.model.ReleaseStatus.PROVIDER_CHECK_FAILED
                    else -> de.anisentinel.app.domain.model.ReleaseStatus.PENDING_CONFIRMATION
                },
                check?.firstAvailableAt?.let(java.time.Instant::ofEpochSecond)
            )
            check?.providerName?.takeIf(String::isNotBlank)?.let { Text(stringResource(R.string.release_provider, it)) }
            check?.sourceAvailableAt?.let { Text(stringResource(R.string.source_available_at, it.localDateTimeText())) }
            check?.firstAvailableAt?.let { Text(stringResource(R.string.first_detected_at, it.localDateTimeText())) }
            check?.lastCheckedAt?.let { Text(stringResource(R.string.calendar_last_provider_check, it.localDateTimeText())) }
            if (check?.status == "CHECK_FAILED") Text(stringResource(R.string.provider_check_failed_neutral), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
fun AnimeDetailScreen(
    scaffoldPadding: PaddingValues,
    animeId: String,
    onBack: () -> Unit,
    focusedSeason: Int? = null,
    focusedEpisode: Int? = null,
    focusedLanguage: String? = null
) {
    val detailViewModel: DetailViewModel = viewModel()
    val state by detailViewModel.state.collectAsState()
    if (state.loading) {
        DetailLoadingState(scaffoldPadding, onBack, loading = true)
        return
    }
    val anime = state.anime
    if (anime == null) {
        DetailLoadingState(scaffoldPadding, onBack, loading = false)
        return
    }
    val isAniList = anime.source == "ANILIST"
    val isMovie = state.justWatchMetadata?.contentType.equals("MOVIE", ignoreCase = true)
    val context = LocalContext.current
    val resolvedStatus = ReleaseStatusResolver().resolve(anime)
    val activeCalendarSeason = state.releases
        .filterNot { it.isHistoricalImport }
        .filter { (it.expectedAt ?: Long.MIN_VALUE) >= java.time.Instant.now().epochSecond }
        .minByOrNull { it.expectedAt ?: Long.MAX_VALUE }?.seasonNumber
        ?: state.releases.filterNot { it.isHistoricalImport }
            .maxByOrNull { it.expectedAt ?: Long.MIN_VALUE }?.seasonNumber
    val canonicalAvailableSeasons = CanonicalSeasonPolicy.visibleSeasons(
        state.canonicalSeasons,
        state.providerSeasonMappings,
        state.releases,
        activeCalendarSeason
    )
    val savedAnimeProvider = state.providerPreferences.firstOrNull { it.seasonNumber == 0 }?.provider
    // Null means automatic mode: merge every confirmed German provider catalogue.
    // AniWorld calendar seasons never define catalogue navigation.
    val seasonStructureProvider = savedAnimeProvider
    val providerSeasonNumbers = ProviderPreferenceUiPolicy.seasonsForProvider(
        seasonStructureProvider, state.canonicalSeasons.map { it.canonicalSeasonNumber },
        state.providerSeasonMappings, state.releases, state.confirmedProviders
    )
    // An explicit provider selection must never fall back to another provider's
    // season catalogue. Calendar rows remain visible as schedule evidence, but
    // provider seasons/episodes stay strictly provider scoped.
    val defaultSeason = focusedSeason?.takeIf { it in providerSeasonNumbers } ?: activeCalendarSeason?.let { active ->
        providerSeasonNumbers.firstOrNull { it == active }
    } ?: providerSeasonNumbers.firstOrNull() ?: focusedSeason ?: activeCalendarSeason ?: 1
    var selectedSeason by rememberSaveable(animeId, savedAnimeProvider) {
        mutableIntStateOf(defaultSeason)
    }
    LaunchedEffect(providerSeasonNumbers) {
        if (providerSeasonNumbers.isNotEmpty() && selectedSeason !in providerSeasonNumbers) {
            selectedSeason = defaultSeason
        }
    }
    val animeDefaultProvider = savedAnimeProvider
    val animeProviderNames = state.confirmedProviders
    val invalidAnimePreference = animeDefaultProvider?.takeIf { selected ->
        animeProviderNames.none { provider ->
            de.anisentinel.app.domain.provider.ProviderVisibilityPolicy.canonicalId(provider) ==
                de.anisentinel.app.domain.provider.ProviderVisibilityPolicy.canonicalId(selected)
        }
    }
    // Automatic mode intentionally stays provider-neutral so all confirmed catalogues
    // can contribute seasons and episodes. An explicit choice remains strictly scoped.
    val effectiveSeasonProvider = animeDefaultProvider
    LaunchedEffect(selectedSeason) {
        if (selectedSeason > 0) detailViewModel.refreshSeasonAvailability(selectedSeason)
    }

    Column(
        Modifier
            .fillMaxSize()
            .testTag(UiTags.DETAIL)
            .padding(scaffoldPadding)
            .background(MaterialTheme.colorScheme.background)
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.Outlined.ArrowBack, contentDescription = stringResource(R.string.back))
            }
            Text(stringResource(R.string.details), style = MaterialTheme.typography.titleLarge)
        }
        AniSentinelPullToRefresh(
            refreshing = state.metadataRefreshing || state.providerChecking,
            onRefresh = detailViewModel::refreshVisibleData,
            modifier = Modifier.fillMaxSize()
        ) {
        LazyColumn(
            contentPadding = PaddingValues(20.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            if (focusedEpisode != null) {
                item {
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
                        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(stringResource(R.string.notification_release_target), style = MaterialTheme.typography.titleMedium)
                            Text("S${focusedSeason ?: 1} · Folge $focusedEpisode · ${focusedLanguage ?: "–"}")
                        }
                    }
                }
            }
            val nowEpoch = java.time.Instant.now().epochSecond
            val activeUpcomingPostponement = state.postponements
                .filter { it.isActive && (it.newExpectedAt ?: Long.MIN_VALUE) > nowEpoch }
                .maxWithOrNull(compareBy<de.anisentinel.app.data.local.ReleasePostponementEntity> {
                    it.newExpectedAt ?: Long.MAX_VALUE
                }.thenBy { it.revision })
            val effectiveReleases = ReleaseDisplayResolver.effectiveReleases(state.releases, state.postponements)
            val displayState = ReleaseDisplayResolver.nextFor(
                state.releases, state.postponements, state.episodeChecks, nowEpoch,
                focusedSeason, focusedEpisode, focusedLanguage
            )
            val nextRelease = displayState?.release
            val cycleLatestConfirmed = ReleaseDisplayResolver.latestConfirmed(
                state.releases, state.episodeChecks,
                nextRelease?.seasonNumber, language = null
            )
            val lastRelease = cycleLatestConfirmed?.let { PreviousReleaseDisplay(it, false) }
                ?: ReleaseDisplayResolver.previousFor(
                    effectiveReleases, nextRelease, nowEpoch, displayState?.originalExpectedAt, state.episodeChecks
                )
            val matchingPostponements = listOfNotNull(displayState?.postponement)
            // An active Dub postponement remains relevant even when the next Sub episode is
            // already further ahead. Show it as a separate fact without changing nextRelease.
            activeUpcomingPostponement?.let { postponement ->
                item {
                    PostponementCard(postponement, Modifier.fillMaxWidth(), showTitle = false, showDiagnostics = false)
                }
            }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    nextRelease?.let { release -> ReleaseHistoryCard(stringResource(R.string.next_release), release, effectiveReleases, state.episodeChecks) }
                    lastRelease?.let { display ->
                        ReleaseHistoryCard(
                            stringResource(if (display.inferred) R.string.previous_expected_release else R.string.last_release),
                            display.release,
                            effectiveReleases,
                            state.episodeChecks,
                            display.inferred
                        )
                    }
                }
            }
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    AnimeCover(anime, Modifier.size(width = 124.dp, height = 172.dp))
                    Column(
                        Modifier.weight(1f).padding(start = 18.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(anime.title, style = MaterialTheme.typography.headlineMedium)
                        CompactPostponementNotice(matchingPostponements, includeExpiredOpenRelease = true)
                        ReleaseCountdownLabel(nextRelease?.expectedAt?.let(java.time.Instant::ofEpochSecond))
                        StatusChip(resolvedStatus)
                        Button(
                            onClick = detailViewModel::toggleFavorite,
                            enabled = state.favorite != null,
                            modifier = Modifier.testTag(UiTags.FAVORITE_BUTTON)
                        ) {
                            if (state.favorite == null) {
                                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(
                                    if (state.favorite == true) {
                                        Icons.Filled.Favorite
                                    } else {
                                        Icons.Outlined.FavoriteBorder
                                    },
                                    contentDescription = null
                                )
                            }
                            Text(
                                stringResource(
                                    if (state.favorite == true) {
                                        R.string.remove_favorite
                                    } else {
                                        R.string.favorite
                                    }
                                ),
                                modifier = Modifier.padding(start = 8.dp)
                            )
                        }
                    }
                }
            }
            item {
                DetailSection(stringResource(R.string.synopsis)) {
                    val justWatchDescription = state.justWatchMetadata?.description
                        ?.takeIf { de.anisentinel.app.data.provider.MetadataTextNormalizer.detectedLanguage(it) == "de" }
                    val fallbackDescription = anime.description
                        ?.takeIf { de.anisentinel.app.data.provider.MetadataTextNormalizer.detectedLanguage(it) == "de" }
                    Text(
                        justWatchDescription
                            ?: fallbackDescription
                            ?: stringResource(R.string.metadata_unavailable),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (state.justWatchMetadata?.descriptionGermanSource == "TRANSLATED_FROM_JUSTWATCH") {
                        Text(stringResource(R.string.synopsis_translated_notice), style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
            item {
                DetailSection(stringResource(R.string.languages)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            onClick = { detailViewModel.setLanguage(LanguagePreference.SUB) },
                            label = { Text(stringResource(R.string.language_sub)) },
                            selected = state.language == LanguagePreference.SUB,
                            leadingIcon = { Icon(Icons.Outlined.Language, null) }
                        )
                        FilterChip(
                            onClick = { detailViewModel.setLanguage(LanguagePreference.DUB) },
                            label = { Text(stringResource(R.string.language_german)) },
                            selected = state.language == LanguagePreference.DUB
                        )
                        FilterChip(
                            onClick = { detailViewModel.setLanguage(LanguagePreference.BOTH) },
                            label = { Text(stringResource(R.string.language_both)) },
                            selected = state.language == LanguagePreference.BOTH
                        )
                    }
                }
            }
            item {
                DetailSection(stringResource(R.string.watch_profile)) {
                    Button(onClick = detailViewModel::cycleWatchProfile) {
                        Text(localizedWatchProfile(state.watchProfileId))
                    }
                    Text(
                        stringResource(R.string.saved_locally),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            item {
                DetailSection(stringResource(R.string.release_monitoring)) {
                    val scheduled = state.scheduledRelease
                    Text(
                        if (state.favorite != true) stringResource(R.string.release_job_not_favorite)
                        else if (scheduled == null) stringResource(R.string.release_job_not_scheduled)
                        else stringResource(
                            R.string.release_job_scheduled,
                            java.time.Instant.ofEpochSecond(scheduled.eventAt)
                                .atZone(java.time.ZoneId.systemDefault())
                                .format(java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy · HH:mm"))
                        ),
                        color = if (scheduled != null) MaterialTheme.colorScheme.tertiary
                            else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    state.latestEpisodeCheck?.let { check ->
                        Text(stringResource(R.string.episode_check_status, localizedReleaseStatus(check.status)))
                        Text(stringResource(R.string.episode_check_target, check.seasonNumber ?: 1, check.episodeNumber ?: 0))
                        check.providerName.takeIf(String::isNotBlank)?.let {
                            Text(stringResource(R.string.release_provider, it))
                        }
                        check.firstAvailableAt?.let { detectedAt ->
                            Text(stringResource(R.string.first_detected_at, detectedAt.localDateTimeText()))
                            state.scheduledRelease?.eventAt?.let { expectedAt ->
                                Text(stringResource(R.string.planned_at, expectedAt.localDateTimeText()))
                            }
                        }
                    }
                }
            }
            item {
                DetailSection(stringResource(R.string.providers)) {
                    val providerSummary = ProviderSummaryResolver.resolve(
                        hasProviderReference = state.confirmedProviders.isNotEmpty(),
                        titleStatus = state.providerAvailability?.status,
                        confirmedEpisodeProviders = state.episodeChecks
                            .filter { it.status.startsWith("AVAILABLE") }
                            .sortedByDescending { it.lastCheckedAt }
                            .map { it.providerName }
                    )
                    val crunchyrollSeriesUrl = state.providerMetadataIdentities
                        .firstOrNull { it.provider.contains("CRUNCHYROLL", true) && it.sourceUrl?.startsWith("https://") == true }
                        ?.sourceUrl
                        ?: state.providerReferences.firstOrNull {
                            it.provider.equals("Crunchyroll", true) && it.seriesUrl?.startsWith("https://") == true
                        }?.seriesUrl
                    val adnIdentity = state.providerMetadataIdentities.firstOrNull {
                        it.provider.startsWith("ADN") && it.providerMarket == "DE"
                    }
                    Text(
                        if (state.confirmedProviders.isNotEmpty() && providerSummary.status != ProviderSummaryStatus.AVAILABLE)
                            stringResource(R.string.confirmed_provider_list, state.confirmedProviders.joinToString(", "))
                        else when (providerSummary.status) {
                            ProviderSummaryStatus.UNKNOWN -> stringResource(R.string.provider_unknown)
                            ProviderSummaryStatus.NOT_CHECKED -> stringResource(R.string.provider_not_checked)
                            ProviderSummaryStatus.AVAILABLE -> providerSummary.provider?.let {
                                stringResource(R.string.provider_episode_availability_confirmed, it)
                            } ?: stringResource(R.string.status_available)
                            ProviderSummaryStatus.NOT_AVAILABLE_YET -> stringResource(R.string.status_not_available_yet)
                            ProviderSummaryStatus.CHECK_FAILED -> stringResource(R.string.status_provider_check_failed)
                        },
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    state.providerReference?.let { reference ->
                        reference.providerMarket?.let { market ->
                        val confirmedAt = reference.lastConfirmedAt?.let {
                            java.time.Instant.ofEpochSecond(it)
                                .atZone(java.time.ZoneId.systemDefault())
                                .format(java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm"))
                        } ?: stringResource(R.string.provider_market_time_unknown)
                        Text(
                            stringResource(R.string.provider_market_diagnostic, market, confirmedAt),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        }
                    }
                    state.providerAvailability?.let { availability ->
                        Text(stringResource(R.string.last_checked_epoch, availability.checkedAt))
                        availability.providerUrl?.let { url ->
                            Button(onClick = { context.openProviderUrlSafely(url) }) {
                                Text(stringResource(R.string.open_provider))
                            }
                        }
                    }
                    if (!isMovie) ProviderPreferenceUiPolicy.confirmedProviderLinks(state.providerReferences).forEach { link ->
                        TextButton(onClick = { context.openProviderUrlSafely(link.url) }) {
                            Text(stringResource(R.string.open_named_provider, link.provider))
                        }
                    }
                    if (state.providerReferences.any {
                            it.provider.equals("Crunchyroll", true) && it.providerMarket == "DE"
                        }) {
                        Button(onClick = detailViewModel::checkProviderNow, enabled = !state.providerChecking) {
                            Text(stringResource(R.string.check_provider_now))
                        }
                    }
                    crunchyrollSeriesUrl?.let { url ->
                        Button(
                            onClick = { detailViewModel.importCrunchyrollHistory(url) },
                            enabled = !state.historyImportRunning
                        ) {
                            Text(stringResource(if (state.historyImportRunning) R.string.historical_import_running else R.string.historical_update_action))
                        }
                    }
                    state.historyImportResult?.let { result ->
                        val parts = result.split(':')
                        Text(
                            if (parts.firstOrNull() == "OK") stringResource(
                                R.string.historical_import_success,
                                parts.getOrNull(1)?.toIntOrNull() ?: 0,
                                parts.getOrNull(2)?.toIntOrNull() ?: 0,
                                parts.getOrNull(3)?.toIntOrNull() ?: 0
                            ) else stringResource(R.string.historical_import_failed),
                            color = if (parts.firstOrNull() == "OK") MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.error
                        )
                    }
                    adnIdentity?.let { identity ->
                        Button(
                            onClick = { detailViewModel.diagnoseAndImportAdnHistory(identity.seriesId) },
                            enabled = !state.historyImportRunning
                        ) { Text(stringResource(R.string.adn_history_diagnostic_action)) }
                    }
                    state.adnHistoryDiagnostics?.let { diagnostic ->
                        val dateFields = diagnostic.observedDateFields.joinToString()
                        Text(stringResource(R.string.adn_history_diagnostic_completed))
                        Text(stringResource(R.string.adn_history_diagnostic_counts,
                            diagnostic.episodeCount, diagnostic.datedEpisodeCount,
                            diagnostic.imported, diagnostic.enriched, diagnostic.conflicts))
                        Text(stringResource(R.string.adn_history_diagnostic_fields,
                            if (dateFields.isBlank()) stringResource(R.string.none) else dateFields))
                        Text(stringResource(R.string.provider_series_id, diagnostic.showId))
                    }
                }
            }
            item {
                DetailSection(stringResource(R.string.genres)) {
                    val genres = de.anisentinel.app.data.provider.MetadataTextNormalizer.normalizeGenres(
                        state.justWatchMetadata?.genres.orEmpty().split(','), state.justWatchGenreLabels
                    )
                    Text(genres.takeIf(List<String>::isNotEmpty)?.joinToString(" · ")
                        ?: stringResource(R.string.metadata_unavailable))
                }
            }
            if (!state.justWatchMetadata?.studios.isNullOrBlank()) item {
                DetailSection(stringResource(R.string.studios)) {
                    val studios = state.justWatchMetadata?.studios.orEmpty().lines()
                        .mapNotNull(de.anisentinel.app.data.provider.MetadataTextNormalizer::decode).distinct()
                    Text(studios.joinToString(" · "))
                }
            }
            if (isMovie) item {
                DetailSection(stringResource(R.string.movie_title)) {
                    Text(stringResource(R.string.movie_no_episodes))
                    ProviderPreferenceUiPolicy.confirmedProviderLinks(state.providerReferences).forEach { link ->
                        TextButton(onClick = { context.openProviderUrlSafely(link.url) }) {
                            Text(stringResource(R.string.open_named_provider, link.provider))
                        }
                    }
                }
            } else {
            item { SectionHeader(stringResource(R.string.episodes)) }
            item {
                DetailSection(stringResource(R.string.preferred_provider_for_anime)) {
                    if (animeProviderNames.isEmpty()) {
                        Text(stringResource(R.string.no_confirmed_dach_provider))
                    } else {
                        FilterChip(
                            selected = animeDefaultProvider == null || invalidAnimePreference != null,
                            onClick = { detailViewModel.clearProviderPreference(0) },
                            label = { Text(stringResource(R.string.provider_automatic)) }
                        )
                        animeProviderNames.forEach { provider ->
                            FilterChip(
                                selected = provider.equals(animeDefaultProvider, true),
                                onClick = { detailViewModel.setProviderPreference(0, provider) },
                                label = { Text(provider) }
                            )
                        }
                        Text(
                            stringResource(R.string.anime_provider_preference_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    invalidAnimePreference?.let { invalid ->
                        Text(
                            stringResource(R.string.provider_preference_no_longer_available, invalid),
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }
            if (savedAnimeProvider != null && providerSeasonNumbers.isEmpty()) item {
                DetailSection(savedAnimeProvider) {
                    val catalogStatus = ProviderCatalogStatusPolicy.resolve(
                        savedAnimeProvider, state.confirmedProviders, state.providerSeasonMappings,
                        state.releases, state.catalogImportRunningProvider, state.catalogImportFailedProviders
                    )
                    if (catalogStatus == ProviderCatalogStatus.PROVIDER_CATALOG_LOADING) CircularProgressIndicator()
                    Text(
                        stringResource(when (catalogStatus) {
                            ProviderCatalogStatus.PROVIDER_CATALOG_LOADING -> R.string.provider_catalog_loading_now
                            ProviderCatalogStatus.PROVIDER_CATALOG_FAILED -> R.string.provider_catalog_temporarily_failed
                            ProviderCatalogStatus.PROVIDER_CATALOG_UNSUPPORTED -> R.string.provider_catalog_not_implemented
                            ProviderCatalogStatus.PROVIDER_EPISODE_PROBE_READY -> R.string.provider_episode_probe_ready
                            ProviderCatalogStatus.PROVIDER_MAPPING_MISSING -> R.string.provider_catalog_mapping_missing
                            ProviderCatalogStatus.PROVIDER_CATALOG_NOT_STARTED -> R.string.provider_catalog_not_started
                            else -> R.string.provider_catalog_loading
                        }, savedAnimeProvider),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            if (providerSeasonNumbers.size > 1) item {
                LazyRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(providerSeasonNumbers, key = { it }) { season ->
                        FilterChip(
                            selected = selectedSeason == season,
                            onClick = { selectedSeason = season },
                            label = {
                                val isCurrentConanSeason = animeId == "aniworld:detektiv-conan" && season == 32 &&
                                    state.providerSeasonMappings.any { mapping ->
                                        mapping.provider == "Crunchyroll" &&
                                            mapping.providerCatalogId == "G6JQVM3ER" &&
                                            mapping.canonicalSeasonNumber == 32 && mapping.available
                                    }
                                Text(if (isCurrentConanSeason) "Staffel 32 (Aktuell)" else "Staffel $season")
                            }
                        )
                    }
                }
            }
            // Calendar rows remain provider-neutral schedule data. Historical catalogue rows,
            // availability checks and deep links must follow the provider selected by the user.
            val providerScopedSeasonReleases = ProviderPreferenceUiPolicy.releasesForProviderSeason(
                state.releases, selectedSeason, effectiveSeasonProvider
            )
            val episodeCandidates = ProviderPreferenceUiPolicy.episodeCandidatesForProviderSeason(
                state.releases, selectedSeason, effectiveSeasonProvider, state.confirmedProviders
            )
            val currentCalendarSeason = state.releases
                .filterNot { it.isHistoricalImport || it.sourceReleaseId.startsWith("crunchyroll-history:") || it.sourceReleaseId.startsWith("adn-history:") }
                .maxOfOrNull { it.seasonNumber ?: 1 }
                ?: providerSeasonNumbers.lastOrNull()
                ?: selectedSeason
            val useHistoricalEpisodes = selectedSeason < currentCalendarSeason
            val currentSeasonCardReleases = ProviderPreferenceUiPolicy.episodeCatalogRows(
                providerScopedSeasonReleases, useHistoricalEpisodes
            )
                .filter { ProviderPreferenceUiPolicy.isVisibleCatalogEpisode(it, java.time.Instant.now().epochSecond) }
            val newestRelevantReleaseIds = (providerScopedSeasonReleases + episodeCandidates)
                .filter { (it.expectedAt ?: Long.MAX_VALUE) <= java.time.Instant.now().epochSecond }
                .sortedByDescending { it.expectedAt ?: Long.MIN_VALUE }
                .take(2)
                .mapTo(mutableSetOf()) { it.sourceReleaseId }
            val selectedSeasonEpisodeCount = currentSeasonCardReleases
                .mapNotNull { it.episodeNumber }
                .maxOrNull() ?: 0
            val confirmedCards = ProviderPreferenceUiPolicy.confirmedEpisodeCards(currentSeasonCardReleases)
            val candidateCards = ProviderPreferenceUiPolicy.episodeCandidateCards(episodeCandidates)
            val visibleCards = if (confirmedCards.isNotEmpty() || candidateCards.isNotEmpty())
                confirmedCards + candidateCards else {
                val fallback = if (isAniList) listOfNotNull(anime.episode.takeIf { it > 0 })
                else EpisodeCardResolver.visibleEpisodeNumbers(selectedSeasonEpisodeCount, currentSeasonCardReleases)
                fallback.map { ProviderPreferenceUiPolicy.EpisodeCard(selectedSeason, it, "fallback:$it", emptyList()) }
            }
            items(visibleCards, key = { it.identityKey }) { card ->
                val episode = card.number
                val cardSeason = card.seasonNumber
                val ambiguousEpisodeNumber = visibleCards.count { it.number == episode } > 1
                val episodeCheckRows = state.episodeChecks
                    .filter {
                        !ambiguousEpisodeNumber && it.episodeNumber == episode &&
                            (it.seasonNumber ?: 1) == cardSeason &&
                            (effectiveSeasonProvider == null ||
                                it.providerName.equals(effectiveSeasonProvider, ignoreCase = true))
                    }
                val concreteCheck = episodeCheckRows
                    .maxByOrNull { it.lastCheckedAt }
                // A later technical failure from a secondary adapter must never hide an
                // already confirmed availability from the official provider catalogue.
                val confirmedConcreteCheck = episodeCheckRows
                    .filter { it.status.startsWith("AVAILABLE_") }
                    .maxByOrNull { it.lastCheckedAt }
                val confirmedLaterEpisode = state.episodeChecks
                    .filter {
                        !ambiguousEpisodeNumber && (it.seasonNumber ?: 1) == cardSeason &&
                            (it.episodeNumber ?: Int.MIN_VALUE) > episode &&
                            it.status.startsWith("AVAILABLE_") &&
                            (effectiveSeasonProvider == null ||
                                it.providerName.equals(effectiveSeasonProvider, ignoreCase = true))
                    }
                    .minByOrNull { it.episodeNumber ?: Int.MAX_VALUE }
                val effectiveAvailableCheck = confirmedConcreteCheck
                    ?: confirmedLaterEpisode
                val availabilityInferredFromLaterEpisode =
                    confirmedConcreteCheck == null && confirmedLaterEpisode != null
                val historicalCandidates = card.releases
                    .filter {
                        ProviderPreferenceUiPolicy.isVisibleCatalogEpisode(it, java.time.Instant.now().epochSecond)
                    }
                val preferredHistoricalLanguage = when (state.language) {
                    de.anisentinel.app.domain.model.LanguagePreference.DUB -> "GER_DUB"
                    de.anisentinel.app.domain.model.LanguagePreference.BOTH -> "GER_DUB"
                    else -> "GER_SUB"
                }
                val historicalRelease = historicalCandidates
                    .filter { it.releaseLanguage == preferredHistoricalLanguage }
                    .ifEmpty { historicalCandidates }
                    .maxByOrNull { it.expectedAt ?: Long.MIN_VALUE }
                val episodeCandidate = card.releases.filterNot { it.isHistoricalImport }
                    .maxByOrNull { it.expectedAt ?: Long.MIN_VALUE }
                // A provider may expose the same work through several official catalogues.
                // Keep one episode card, but retain one deep link per catalogue.
                val historicalDeepLinks = historicalCandidates
                    .filter { it.releaseLanguage == preferredHistoricalLanguage }
                    .ifEmpty { historicalCandidates }
                    .mapNotNull { release ->
                        release.providerUrl?.takeIf { it.startsWith("https://") }?.let { release to it }
                    }
                    .distinctBy { (_, url) -> url }
                val selectedCatalogId = historicalRelease?.sourceReleaseId
                    ?.substringAfter("crunchyroll-history:", "")
                    ?.substringAfter(":", "")
                    ?.substringBefore(":s")
                    ?.takeIf(String::isNotBlank)
                val identity = state.providerMetadataIdentities.firstOrNull {
                    it.seriesId == selectedCatalogId
                } ?: state.providerMetadataIdentities.firstOrNull {
                    it.episodeNumber == episode && (it.seasonNumber ?: 1) == cardSeason
                } ?: state.providerMetadataIdentities.firstOrNull { it.episodeNumber == null }
                val providerDeepLink = historicalRelease?.providerUrl?.takeIf { it.startsWith("https://") }
                    ?: concreteCheck?.providerUrl?.takeIf { it.startsWith("https://") }
                    ?: state.providerReferences.firstOrNull {
                        it.provider.equals(effectiveSeasonProvider, true) && it.seriesUrl?.startsWith("https://") == true
                    }?.seriesUrl
                val concreteOfferProviders = state.justWatchOffers
                    .filter { it.episodeNumber == episode }
                    .map { it.providerName }
                    .distinct()
                val availabilityText = when {
                    availabilityInferredFromLaterEpisode && effectiveAvailableCheck != null ->
                        stringResource(
                            R.string.episode_probably_available_at,
                            de.anisentinel.app.domain.provider.StreamingProviderPolicy
                                .displayName(effectiveAvailableCheck.providerName)
                        )
                    effectiveAvailableCheck != null ->
                        stringResource(
                            R.string.episode_available_at,
                            de.anisentinel.app.domain.provider.StreamingProviderPolicy
                                .displayName(effectiveAvailableCheck.providerName)
                        )
                    historicalRelease?.releaseStatus?.startsWith("AVAILABLE") == true ->
                        stringResource(
                            R.string.episode_available_at,
                            de.anisentinel.app.domain.provider.StreamingProviderPolicy.displayName(
                                historicalRelease.provider ?: state.providerReferences.firstOrNull()?.provider ?: "Provider"
                            )
                        )
                    historicalRelease?.provider.equals("Apple TV", true) &&
                        historicalRelease?.releaseStatus == "CATALOGUED" ->
                        stringResource(R.string.episode_catalogued_at_apple_tv)
                    historicalRelease?.releaseStatus == "CATALOGUED" ->
                        stringResource(
                            R.string.episode_catalogued_at_provider,
                            de.anisentinel.app.domain.provider.StreamingProviderPolicy.displayName(
                                historicalRelease.provider ?: "Provider"
                            )
                        )
                    concreteOfferProviders.isNotEmpty() -> stringResource(R.string.episode_not_confirmed_checked)
                    concreteCheck != null ->
                        stringResource(R.string.episode_not_confirmed_checked)
                    state.providerReferences.isNotEmpty() -> stringResource(R.string.episode_not_confirmed_checked)
                    else -> stringResource(R.string.provider_availability_unknown)
                }
                val isConfirmedAvailable = effectiveAvailableCheck != null ||
                    historicalRelease?.releaseStatus?.startsWith("AVAILABLE") == true
                val showAvailabilityCheck = AvailabilityActionPolicy.showCheck(
                    (historicalRelease ?: episodeCandidate)?.sourceReleaseId,
                    newestRelevantReleaseIds, isConfirmedAvailable
                )
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant
                    )
                ) {
                    Column(Modifier.fillMaxWidth().padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Outlined.PlaylistPlay,
                                null,
                                tint = MaterialTheme.colorScheme.secondary
                            )
                            Text(stringResource(R.string.episode_number, episode), Modifier.padding(start = 12.dp))
                        }
                        Column(Modifier.padding(top = 8.dp)) {
                            (historicalRelease ?: episodeCandidate)?.episodeTitle?.takeIf(String::isNotBlank)?.let {
                                Text(it, style = MaterialTheme.typography.titleSmall)
                            }
                            historicalRelease?.providerEpisodeDuration?.takeIf(String::isNotBlank)?.let {
                                Text(it, style = MaterialTheme.typography.bodySmall)
                            }
                            historicalRelease?.providerEpisodeDescription?.takeIf(String::isNotBlank)?.let {
                                Text(it, style = MaterialTheme.typography.bodySmall)
                            }
                            Text(availabilityText)
                            confirmedConcreteCheck?.firstAvailableAt?.let { detectedAt ->
                                Text(
                                    stringResource(R.string.first_detected_at, detectedAt.localDateTimeText()),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.tertiary
                                )
                            }
                            if (availabilityInferredFromLaterEpisode) {
                                Text(
                                    stringResource(
                                        R.string.episode_available_inferred_from_later,
                                        confirmedLaterEpisode?.episodeNumber ?: episode
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.tertiary
                                )
                            }
                        }
                    }
                    if (historicalRelease != null || episodeCandidate != null || providerDeepLink != null || identity != null) {
                        Column(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Column(
                                Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                historicalRelease?.takeIf {
                                    showAvailabilityCheck && it.releaseStatus != "CATALOGUED"
                                }?.let { release ->
                                    Button(
                                        modifier = Modifier.fillMaxWidth(),
                                        enabled = !state.providerChecking,
                                        onClick = { detailViewModel.diagnoseHistoricalEpisode(release.sourceReleaseId) }
                                    ) {
                                        Text(stringResource(if (state.providerChecking) R.string.diagnostic_check_running else R.string.diagnostic_check_now))
                                    }
                                }
                                val linksToRender = historicalDeepLinks.ifEmpty {
                                    providerDeepLink?.let { listOf(null to it) }.orEmpty()
                                }
                                linksToRender.forEach { (release, url) ->
                                    Button(
                                        modifier = Modifier.fillMaxWidth(),
                                        onClick = { context.openProviderUrlSafely(url) }
                                    ) {
                                        Text("${release?.provider ?: "Provider"} · ${stringResource(R.string.open_at_provider)}")
                                    }
                                }
                                episodeCandidate?.takeIf {
                                    showAvailabilityCheck && (it.expectedAt ?: Long.MAX_VALUE) <=
                                        java.time.Instant.now().epochSecond
                                }?.let { release ->
                                    Button(
                                        modifier = Modifier.fillMaxWidth(),
                                        enabled = !state.providerChecking,
                                        onClick = { detailViewModel.checkReleaseAvailability(release.sourceReleaseId) }
                                    ) {
                                        Text(stringResource(if (state.providerChecking) R.string.diagnostic_check_running else R.string.diagnostic_check_now))
                                    }
                                }
                            }
                        }
                    }
                }
            }
            item {
                DetailSection(stringResource(R.string.release_history)) {
                    val sourceGroups = state.releases
                        .filter { (it.seasonNumber ?: 1) == selectedSeason }
                        .groupBy { release ->
                        when {
                            release.isHistoricalImport -> release.provider ?: "Provider"
                            release.metadataSource == "ANIWORLD_CALENDAR" -> "AniWorld"
                            else -> release.provider ?: release.metadataSource
                        }
                        }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.Timeline, null, tint = MaterialTheme.colorScheme.primary)
                        Column(Modifier.padding(start = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (sourceGroups.isEmpty()) {
                                Text(stringResource(if (isAniList) R.string.metadata_unavailable else R.string.release_history_empty))
                            } else {
                                sourceGroups.toSortedMap().forEach { (source, releases) ->
                                    val historical = releases.count { it.isHistoricalImport }
                                    Text(
                                        stringResource(R.string.release_history_source_count, source, releases.size),
                                        color = if (historical > 0) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurface
                                    )
                                }
                            }
                        }
                    }
                }
            }
            }
            item { Spacer(Modifier.height(20.dp)) }
        }
    }
}
}

internal fun Long.localDateTimeText(): String = java.time.Instant.ofEpochSecond(this)
    .atZone(java.time.ZoneId.systemDefault())
    .format(java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy · HH:mm 'Uhr'"))

internal fun semanticAvailabilityCheck(
    release: de.anisentinel.app.data.local.EpisodeReleaseEntity,
    releases: List<de.anisentinel.app.data.local.EpisodeReleaseEntity>,
    checks: List<de.anisentinel.app.data.local.EpisodeProviderAvailabilityEntity>
): de.anisentinel.app.data.local.EpisodeProviderAvailabilityEntity? {
    val semanticReleaseIds = releases.asSequence()
        .filter {
            it.animeId == release.animeId &&
                (it.seasonNumber ?: 1) == (release.seasonNumber ?: 1) &&
                it.episodeNumber == release.episodeNumber &&
                it.releaseLanguage == release.releaseLanguage
        }
        .mapTo(mutableSetOf()) { it.sourceReleaseId }
        .apply { add(release.sourceReleaseId) }
    return checks.asSequence()
        .filter { it.releaseId in semanticReleaseIds }
        .filter {
            when (release.releaseLanguage) {
                "GER_SUB" -> it.germanSubAvailable != false
                "GER_DUB" -> it.germanDubAvailable != false
                else -> true
            }
        }
        .maxWithOrNull(compareBy<de.anisentinel.app.data.local.EpisodeProviderAvailabilityEntity> {
            if (it.status.startsWith("AVAILABLE_")) 1 else 0
        }.thenBy { it.lastCheckedAt })
}

@Composable
private fun localizedReleaseLanguage(value: String?): String = stringResource(
    when (value) {
        "GER_SUB" -> R.string.release_language_sub
        "GER_DUB" -> R.string.release_language_dub
        else -> R.string.none
    }
)

@Composable
internal fun localizedReleaseStatus(value: String?): String = stringResource(
    when {
        value == "SCHEDULED" -> R.string.release_status_scheduled
        value?.startsWith("AVAILABLE") == true -> R.string.release_status_available
        value == "NOT_AVAILABLE_YET" -> R.string.release_status_not_available
        value == "CHECK_FAILED" -> R.string.release_status_check_failed
        value in setOf("POSTPONED", "RESCHEDULED", "DELAYED", "DELAYED_CONFIRMED") -> R.string.release_status_postponed
        else -> R.string.release_status_not_available
    }
)

private fun android.content.Context.openProviderUrlSafely(url: String): Boolean {
    val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return false
    if (uri.scheme !in setOf("https", "http") || uri.host.isNullOrBlank()) return false
    return runCatching {
        startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    }.getOrDefault(false)
}

@Composable
private fun DetailLoadingState(
    scaffoldPadding: PaddingValues,
    onBack: () -> Unit,
    loading: Boolean
) {
    Column(
        Modifier.fillMaxSize().padding(scaffoldPadding).background(
            MaterialTheme.colorScheme.background
        )
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(Icons.Outlined.ArrowBack, contentDescription = stringResource(R.string.back))
            }
            Text(stringResource(R.string.details), style = MaterialTheme.typography.titleLarge)
        }
        if (loading) {
            CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally).padding(32.dp))
        } else {
            Text(
                stringResource(R.string.detail_not_found),
                modifier = Modifier.padding(24.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
internal fun localizedWatchProfile(profileId: String): String = stringResource(
    when (profileId) {
        "30s" -> R.string.profile_30_seconds
        "1m" -> R.string.profile_1_minute
        "2m" -> R.string.profile_2_minutes
        "5m" -> R.string.profile_5_minutes
        "10m" -> R.string.profile_10_minutes
        "15m" -> R.string.profile_15_minutes
        "30m" -> R.string.profile_30_minutes
        "1h" -> R.string.profile_1_hour
        "automatic" -> R.string.profile_automatic
        else -> R.string.profile_automatic
    }
)

@Composable
private fun DetailSection(title: String, content: @Composable () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(
            Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}
