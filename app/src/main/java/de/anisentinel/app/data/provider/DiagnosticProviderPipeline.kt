package de.anisentinel.app.data.provider

import de.anisentinel.app.data.local.AnimeExternalIdEntity
import de.anisentinel.app.data.local.AnimeEntity
import de.anisentinel.app.data.local.AniSentinelDao
import de.anisentinel.app.data.local.EpisodeProviderAvailabilityEntity
import de.anisentinel.app.data.local.JustWatchOfferEntity
import de.anisentinel.app.data.local.JustWatchTitleMatchEntity
import de.anisentinel.app.data.local.ProviderReferenceEntity
import de.anisentinel.app.data.local.ProviderMetadataIdentityEntity
import de.anisentinel.app.data.local.JustWatchCatalogTitleEntity
import de.anisentinel.app.domain.provider.*
import de.anisentinel.app.data.release.AniWorldEpisodeFallbackChecker
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import de.anisentinel.app.background.ProviderCheckTrace
import java.util.concurrent.ConcurrentHashMap

data class ProviderPipelineRun(val matched: Int, val checked: Int, val failed: Int)

class ProviderPipelineRepository(
    private val dao: AniSentinelDao,
    private val source: JustWatchPartnerSource,
    private val checker: ProviderEpisodeChecker,
    private val aniWorldFallback: AniWorldEpisodeFallbackChecker,
    private val metadataAdapters: List<ProviderMetadataAdapter> = emptyList(),
) {
    private val titleSyncMutex = Mutex()
    private val releaseMutexes = ConcurrentHashMap<String, Mutex>()
    private var lastCompletedAt: Instant? = null
    val liveJustWatchStatus: String = "UNOFFICIAL_JUSTWATCH_DIAGNOSTIC"

    suspend fun sync(now: Instant = Instant.now()): ProviderPipelineRun = syncTitleProviders(now)

    suspend fun syncTitleProviders(
        now: Instant = Instant.now(),
        animeIds: Set<String>? = null,
        limit: Int = 150
    ): ProviderPipelineRun = titleSyncMutex.withLock {
        require(limit in 1..150)
        if (animeIds == null && lastCompletedAt?.isAfter(now.minusSeconds(10 * 60)) == true) {
            return@withLock ProviderPipelineRun(0, 0, 0)
        }
        // Never mutate cached provider evidence before a network refresh succeeds.
        val due = dao.dueAniWorldReleases(now.epochSecond, now.minusSeconds(7 * 86_400).epochSecond, 100)
        val upcoming = dao.nextAniWorldReleases(now.epochSecond, 150)
        val releases = providerSyncCandidates(due, upcoming, 150)
            .asSequence()
            .filter { animeIds == null || it.animeId in animeIds }
            .distinctBy { it.animeId }
            .take(limit)
            .toList()
        if (releases.isEmpty()) return@withLock ProviderPipelineRun(0, 0, 0)
        var matched = 0; var checked = 0; var failed = 0
        for (release in releases) {
            val anime = dao.anime(release.animeId) ?: continue
            val storedMatch = dao.justWatchMatches(release.animeId)
                .firstOrNull { it.status == "MATCHED" && it.justWatchId != null }
            val context = providerMatchContext(anime.seasonYear, release.expectedAt, storedMatch?.releaseYear)
            // Provider discovery is title-level only. Do not query JustWatch seasons/episodes here;
            // concrete episode availability is exclusively checked by the official provider path.
            val resolved = lookupMatchedProvider(anime, context.seriesStartYear, storedMatch?.justWatchId)
            if (resolved == null) { failed++; continue }
            val (lookup, decision) = resolved
            when (decision) {
                is TitleMatchDecision.Unique -> {
                    val matchId = "jw-match:${release.animeId}"
                    val candidate = decision.match
                    dao.upsertJustWatchMatches(listOf(JustWatchTitleMatchEntity(matchId, release.animeId,
                        candidate.justWatchId, candidate.tmdbId?.toString(), candidate.title, candidate.releaseYear,
                        candidate.contentType, candidate.matchConfidence.name, "MATCHED",
                        "UNOFFICIAL_JUSTWATCH_DIAGNOSTIC", now.epochSecond, null)))
                    dao.upsertExternalIds(listOf(AnimeExternalIdEntity("JUSTWATCH", candidate.justWatchId, release.animeId,
                        lookup.offers.firstOrNull()?.offerUrl)))
                    lookup.catalogTitles.firstOrNull { it.justWatchId == candidate.justWatchId }?.let { catalog ->
                        dao.upsertJustWatchCatalogTitles(listOf(catalog.toEntity(release.animeId)))
                        persistCatalogProviderReferences(release.animeId, catalog, now)
                    }
                    val offers = lookup.offers.filter {
                        it.justWatchId == candidate.justWatchId && StreamingProviderPolicy.isStreaming(it.providerName)
                    }
                    dao.upsertJustWatchOffers(offers.map { offer -> JustWatchOfferEntity(
                        "jw-offer:${release.animeId}:${offer.providerId}:${offer.seasonNumber}:${offer.episodeNumber}:${offer.monetizationType}", matchId,
                        offer.providerId, offer.providerName, offer.seasonNumber, offer.episodeNumber,
                        offer.monetizationType.name, offer.presentationType, offer.audioLanguages.sorted().joinToString(","),
                        offer.subtitleLanguages.sorted().joinToString(","), offer.offerUrl, offer.fetchedAt.epochSecond,
                        "UNOFFICIAL_JUSTWATCH_DIAGNOSTIC") })
                    offers.distinctBy { it.providerId }.forEach { offer ->
                        val priorUrl = dao.providerReferences(release.animeId)
                            .firstOrNull { it.provider.equals(offer.providerName, true) }?.seriesUrl
                        dao.upsertProviderReference(ProviderReferenceEntity(
                            release.animeId, offer.providerName, offer.offerUrl ?: priorUrl,
                            "UNOFFICIAL_JUSTWATCH_DIAGNOSTIC", offer.offerUrl, now.epochSecond,
                            ProviderMarketPolicy.GERMANY
                        ))
                    }
                    matched++
                }
                is TitleMatchDecision.Ambiguous -> {
                    dao.upsertJustWatchMatches(listOf(JustWatchTitleMatchEntity("jw-ambiguous:${release.animeId}", release.animeId,
                        null, null, anime.titleGerman, anime.seasonYear, "SHOW", "LOW", "AMBIGUOUS",
                        "UNOFFICIAL_JUSTWATCH_DIAGNOSTIC", now.epochSecond,
                        providerMatchDiagnostic(anime.id, anime.titleGerman, context, lookup.matches, "AMBIGUOUS"))))
                }
                TitleMatchDecision.NoMatch -> dao.upsertJustWatchMatches(listOf(
                    JustWatchTitleMatchEntity("jw-nomatch:${release.animeId}", release.animeId,
                        null, null, anime.titleGerman, context.seriesStartYear, "SHOW", "LOW", "NO_MATCH",
                        "UNOFFICIAL_JUSTWATCH_DIAGNOSTIC", now.epochSecond,
                        providerMatchDiagnostic(anime.id, anime.titleGerman, context, lookup.matches, "NO_MATCH"))
                ))
            }
        }
        if (animeIds == null) lastCompletedAt = now
        ProviderPipelineRun(matched, checked, failed)
    }

    suspend fun checkEpisode(releaseId: String, now: Instant = Instant.now()): ProviderPipelineRun =
        releaseMutex(releaseId).withLock {
            val release = dao.release(releaseId) ?: return@withLock ProviderPipelineRun(0, 0, 1)
            checkSingleRelease(release, now)
        }

    /** Manual historical diagnostic: no release status, expectedAt, scheduler or notification mutation. */
    suspend fun diagnoseHistoricalEpisode(releaseId: String, now: Instant = Instant.now()): ProviderPipelineRun =
        releaseMutex(releaseId).withLock {
            val release = dao.release(releaseId) ?: return@withLock ProviderPipelineRun(0, 0, 1)
            val episode = release.episodeNumber ?: return@withLock ProviderPipelineRun(0, 0, 1)
            val anime = dao.anime(release.animeId) ?: return@withLock ProviderPipelineRun(0, 0, 1)
            val references = dao.providerReferences(release.animeId)
            runMetadataProbes(release, anime.titleGerman, episode, references, now)
            val rows = dao.episodeProviderAvailability(releaseId).filter { row ->
                metadataAdapters.any { it.adapterId == row.source }
            }
            ProviderPipelineRun(0, rows.size, rows.count { it.status == EpisodeAvailabilityStatus.CHECK_FAILED.name })
        }

    suspend fun checkDueEpisodes(now: Instant = Instant.now()): ProviderPipelineRun {
        val oldest = now.minusSeconds(7 * 86_400).epochSecond
        val releases = (
            dao.dueFavoriteReleases(now.epochSecond, oldest) +
                dao.fallbackConfirmedReleasesAwaitingDirectCheck(now.epochSecond, oldest)
            )
            .groupBy(::releaseKey)
            .values
            .map { duplicates -> duplicates.minBy { if (it.animeId.startsWith("aniworld:episode-")) 1 else 0 } }
        return releases.fold(ProviderPipelineRun(0, 0, 0)) { total, release ->
            val run = releaseMutex(release.sourceReleaseId).withLock { checkSingleRelease(release, now) }
            ProviderPipelineRun(total.matched + run.matched, total.checked + run.checked, total.failed + run.failed)
        }
    }

    private fun releaseMutex(releaseId: String): Mutex =
        releaseMutexes.getOrPut(releaseId) { Mutex() }

    private suspend fun checkSingleRelease(
        release: de.anisentinel.app.data.local.EpisodeReleaseEntity,
        now: Instant
    ): ProviderPipelineRun {
        val episode = release.episodeNumber ?: return ProviderPipelineRun(0, 0, 1)
        val anime = dao.anime(release.animeId) ?: return ProviderPipelineRun(0, 0, 1)
        val storedMatch = dao.justWatchMatches(release.animeId)
            .firstOrNull { it.status == "MATCHED" && it.justWatchId != null }
        val context = providerMatchContext(anime.seasonYear, release.expectedAt, storedMatch?.releaseYear)
        dao.updateReleaseStatus(release.sourceReleaseId, "CHECKING")
        ProviderCheckTrace.event(
            release.sourceReleaseId, "DIRECT_PROVIDER_PIPELINE_STARTED", now,
            "expectedAt=${release.expectedAt ?: "unknown"}"
        )

        // JustWatch resolves title/provider identity only. Its availability must never become
        // episode evidence; cached provider identities remain usable during resolver outages.
        val resolved = lookupMatchedProvider(anime, context.seriesStartYear, storedMatch?.justWatchId)
        val success = resolved?.first
        val selectedId = (resolved?.second as? TitleMatchDecision.Unique)?.match?.justWatchId
            ?: storedMatch?.justWatchId
        success?.catalogTitles?.firstOrNull { it.justWatchId == selectedId }?.let {
            persistCatalogProviderReferences(release.animeId, it, now)
        }
        // JustWatch is deliberately provider discovery only. Its episode offers are neither positive
        // nor negative evidence for a concrete provider episode. The official provider checker below
        // is the sole primary source for season, episode and language availability.
        success?.offers.orEmpty()
            .filter { it.justWatchId == selectedId }
            .distinctBy { it.providerId }
            .forEach { offer ->
                val priorUrl = dao.providerReferences(release.animeId)
                    .firstOrNull { it.provider.equals(offer.providerName, true) }?.seriesUrl
                dao.upsertProviderReference(ProviderReferenceEntity(
                    release.animeId, offer.providerName, offer.offerUrl ?: priorUrl,
                    "UNOFFICIAL_JUSTWATCH_DIAGNOSTIC", offer.offerUrl, now.epochSecond,
                    ProviderMarketPolicy.GERMANY
                ))
            }

        val providerReferences = dao.providerReferences(release.animeId)
        val selectedProviders = ProviderSelectionPolicy.select(
            release.seasonNumber ?: 1,
            providerReferences,
            dao.providerSeasonMappings(release.animeId, release.seasonNumber ?: 1),
            dao.providerPreferences(release.animeId, release.seasonNumber ?: 1)
        ).references
        // The preference controls presentation/deep-link choice only. Availability checks must
        // cover every German streaming provider discovered by JustWatch so a negative result from
        // one catalogue cannot hide a valid release at another provider.
        val directProbeProviders = providerReferences.filter {
            ProviderMarketPolicy.isAppMarket(it.providerMarket) &&
                metadataAdapters.any { adapter -> adapter.supports(it.provider) }
        }.distinctBy { it.provider.lowercase() }
        runMetadataProbes(release, anime.titleGerman, episode, directProbeProviders, now)
        val directCandidates = providerReferences.filter {
            it.provider.contains("Crunchyroll", ignoreCase = true) &&
                !it.provider.contains("Amazon", ignoreCase = true) &&
                !it.provider.contains("Channel", ignoreCase = true) &&
                ProviderMarketPolicy.isAppMarket(it.providerMarket)
        }.distinctBy { it.provider.lowercase() }
        var directNegative = false
        var directChecked = false
        directCandidates.forEach { reference ->
            val result = checker.checkEpisode(
                providerId = reference.provider,
                title = anime.titleGerman,
                seasonNumber = release.seasonNumber,
                episodeNumber = episode,
                expectedLanguage = release.releaseLanguage,
                providerUrl = reference.seriesUrl,
                expectedAt = release.expectedAt?.let(Instant::ofEpochSecond)
            )
            persistCheck(
                release.sourceReleaseId,
                release.seasonNumber,
                episode,
                release.releaseLanguage,
                reference.provider,
                reference.seriesUrl,
                result,
                now,
                release.expectedAt
            )
            when (result) {
                is ProviderEpisodeCheckResult.Checked -> {
                    directChecked = true
                    if (!result.availability.episodeFound) directNegative = true
                }
                is ProviderEpisodeCheckResult.Failed -> Unit
            }
        }
        val directFailed = !directChecked && dao.episodeProviderAvailability(release.sourceReleaseId)
            .filterNot { it.source == "ANIWORLD_CALENDAR_FALLBACK_V15" || it.source == "UNOFFICIAL_JUSTWATCH_DIAGNOSTIC" }
            .none { it.status == EpisodeAvailabilityStatus.NOT_AVAILABLE_YET.name || it.status.startsWith("AVAILABLE_") }

        if (isExpectedLanguageAvailable(
                release.sourceReleaseId, release.releaseLanguage,
                excludedSources = setOf("ANIWORLD_CALENDAR_FALLBACK_V15")
            )) {
            markSemanticReleaseAvailable(release)
            return ProviderPipelineRun(if (selectedId != null) 1 else 0, 1, 0)
        }

        val directRows = dao.episodeProviderAvailability(release.sourceReleaseId)
            .filterNot { it.source == "ANIWORLD_CALENDAR_FALLBACK_V15" || it.source == "UNOFFICIAL_JUSTWATCH_DIAGNOSTIC" }
        val directConclusiveNegative = directRows.any { it.status == EpisodeAvailabilityStatus.NOT_AVAILABLE_YET.name }
        val fallbackAllowed = release.expectedAt?.let { now.epochSecond >= it + 10 * 60 } == true
        // At T+10 AniWorld becomes an independent safety signal. A conclusive negative
        // provider result must not suppress it; direct checks still ran first in this pass.
        if (!shouldUseAniWorldFallback(
                directAvailable = false,
                directConclusiveNegative = directConclusiveNegative || directChecked,
                directFailed = directFailed,
                fallbackAllowed = fallbackAllowed
            )) {
            dao.updateReleaseStatus(release.sourceReleaseId, "PENDING_CONFIRMATION")
            return ProviderPipelineRun(if (selectedId != null) 1 else 0, 1, 0)
        }

        val sourceReference = dao.releaseSourceReferences(release.sourceReleaseId)
            .firstOrNull { it.sourceKind == "ANIWORLD_CALENDAR" }
        val fallback = aniWorldFallback.check(
            sourceReference?.externalId,
            release.seasonNumber,
            episode,
            release.releaseLanguage
        )
        val displayProvider = de.anisentinel.app.domain.provider.StreamingProviderPolicy
            .confirmedDisplayProvider(directCandidates.map { it.provider })
            ?: de.anisentinel.app.domain.provider.StreamingProviderPolicy
                .confirmedDisplayProvider(selectedProviders.map { it.provider })
            ?: ""
        val displayProviderUrl = selectedProviders
            .firstOrNull { it.provider.equals(displayProvider, ignoreCase = true) }
            ?.seriesUrl
        persistCheck(
            release.sourceReleaseId,
            release.seasonNumber,
            episode,
            release.releaseLanguage,
            displayProvider,
            displayProviderUrl,
            fallback,
            now,
            release.expectedAt,
            providerIdOverride = "ANIWORLD_FALLBACK",
            persistenceSource = "ANIWORLD_CALENDAR_FALLBACK_V15"
        )
        if (isExpectedLanguageAvailable(release.sourceReleaseId, release.releaseLanguage)) {
            markSemanticReleaseAvailable(release)
            return ProviderPipelineRun(if (selectedId != null) 1 else 0, 1, 0)
        }
        val fallbackNegative = fallback is ProviderEpisodeCheckResult.Checked && !fallback.availability.episodeFound
        val finalStatus = if (directNegative && fallbackNegative) "DELAYED_CONFIRMED" else "OVERDUE_UNCONFIRMED"
        dao.updateReleaseStatus(release.sourceReleaseId, finalStatus)
        return ProviderPipelineRun(if (selectedId != null) 1 else 0, 1, if (finalStatus == "OVERDUE_UNCONFIRMED") 1 else 0)
    }

    private suspend fun markSemanticReleaseAvailable(
        release: de.anisentinel.app.data.local.EpisodeReleaseEntity
    ) {
        val episode = release.episodeNumber ?: return
        dao.updateSemanticReleaseStatus(
            animeId = release.animeId,
            seasonNumber = release.seasonNumber ?: 1,
            episodeNumber = episode,
            releaseLanguage = release.releaseLanguage,
            status = "AVAILABLE"
        )
    }

    /** Experimental probes run beside the established path and never promote a release by themselves. */
    private suspend fun runMetadataProbes(
        release: de.anisentinel.app.data.local.EpisodeReleaseEntity,
        title: String,
        episode: Int,
        references: List<ProviderReferenceEntity>,
        now: Instant
    ) = coroutineScope {
        val titleAliases = (dao.justWatchMatches(release.animeId)
            .filter { it.status == "MATCHED" }
            .mapNotNull { it.title.takeIf(String::isNotBlank) } +
            listOfNotNull(dao.justWatchCatalogTitleForAnime(release.animeId)?.title))
            .toSet()
        metadataAdapters.flatMap { adapter ->
            references.filter { adapter.supports(it.provider) && ProviderMarketPolicy.isAppMarket(it.providerMarket) }
                .take(1)
                .map { reference -> async {
                    val cached = dao.providerMetadataIdentity(release.animeId, adapter.adapterId, ProviderMarketPolicy.GERMANY)
                        ?.let { ProviderMetadataIdentity(it.provider, it.providerMarket, it.seriesId, it.seasonId, it.episodeId, it.sourceUrl, it.seasonNumber) }
                    val request = ProviderMetadataProbeRequest(
                        release.animeId, title, release.seasonNumber, episode, release.releaseLanguage,
                        ProviderMarketPolicy.GERMANY, reference.seriesUrl, release.expectedAt?.let(Instant::ofEpochSecond),
                        titleAliases
                    )
                    Triple(adapter, reference, adapter.probe(request, cached))
                } }
        }.awaitAll().forEach { (adapter, reference, result) ->
            val diagnostic = when (result) {
                is ProviderMetadataProbeResult.NotAvailableYet -> result.diagnostic
                is ProviderMetadataProbeResult.CheckFailed -> result.code
                is ProviderMetadataProbeResult.Available -> result.availability.evidenceType
            }
            ProviderCheckTrace.event(
                release.sourceReleaseId, "DIRECT_PROVIDER_RESPONSE",
                result.checkedAt,
                "adapter=${adapter.adapterId};result=${result.javaClass.simpleName};diagnostic=$diagnostic"
            )
            persistMetadataProbe(release, adapter, reference, result, now)
        }
    }

    private suspend fun persistMetadataProbe(
        release: de.anisentinel.app.data.local.EpisodeReleaseEntity,
        adapter: ProviderMetadataAdapter,
        reference: ProviderReferenceEntity,
        result: ProviderMetadataProbeResult,
        now: Instant
    ) {
        val identity = when (result) {
            is ProviderMetadataProbeResult.Available -> result.identity
            is ProviderMetadataProbeResult.NotAvailableYet -> result.identity
            is ProviderMetadataProbeResult.CheckFailed -> null
        }
        identity?.let {
            dao.upsertProviderMetadataIdentity(ProviderMetadataIdentityEntity(
                "provider-identity:${release.animeId}:${adapter.adapterId}:DE", release.animeId,
                adapter.adapterId, "DE", it.seriesId, release.seasonNumber, release.episodeNumber, it.seasonId, it.episodeId,
                it.sourceUrl, result.checkedAt.epochSecond
            ))
            val canonicalSeason = release.seasonNumber ?: 1
            dao.upsertAnimeSeason(de.anisentinel.app.data.local.AnimeSeasonEntity(
                release.animeId, canonicalSeason, adapter.adapterId, result.checkedAt.epochSecond
            ))
            // A single negative episode probe cannot revoke an already confirmed
            // season or create a provider catalogue from a title-level match.
            if (result is ProviderMetadataProbeResult.Available) {
                dao.upsertProviderSeasonMapping(de.anisentinel.app.data.local.ProviderSeasonMappingEntity(
                    animeId = release.animeId,
                    canonicalSeasonNumber = canonicalSeason,
                    provider = reference.provider,
                    providerSeasonNumber = it.seasonNumber,
                    providerSeriesId = it.seriesId,
                    providerSeasonId = it.seasonId,
                    providerSeriesUrl = it.sourceUrl ?: reference.seriesUrl,
                    region = "DE",
                    available = true,
                    lastConfirmedAt = result.checkedAt.epochSecond
                ))
            }
        }
        val availability = (result as? ProviderMetadataProbeResult.Available)?.availability
        val status = when (result) {
            is ProviderMetadataProbeResult.Available -> EpisodeStatusResolver.resolve(
                release.releaseLanguage, ProviderEpisodeCheckResult.Checked(result.availability)
            ).name
            is ProviderMetadataProbeResult.NotAvailableYet -> EpisodeAvailabilityStatus.NOT_AVAILABLE_YET.name
            is ProviderMetadataProbeResult.CheckFailed -> EpisodeAvailabilityStatus.CHECK_FAILED.name
        }
        val id = "availability:${release.sourceReleaseId}:${adapter.adapterId}"
        val old = dao.episodeAvailability(id)
        val available = status.startsWith("AVAILABLE_")
        val correctLegacyAdnSeasonMapping = adapter.adapterId == "ADN_STRUCTURED_METADATA_PROBE" &&
            (release.seasonNumber ?: 1) > 1 && old?.evidenceType == "OFFICIAL_STRUCTURED_METADATA" &&
            result is ProviderMetadataProbeResult.NotAvailableYet
        val preserveConfirmed = !correctLegacyAdnSeasonMapping &&
            shouldPreserveConfirmedAvailability(old?.status, old?.firstAvailableAt, status)
        val persistedStatus = if (preserveConfirmed) requireNotNull(old).status else status
        dao.upsertEpisodeProviderAvailability(listOf(EpisodeProviderAvailabilityEntity(
            id, release.sourceReleaseId, adapter.adapterId, reference.provider,
            release.seasonNumber, release.episodeNumber, persistedStatus,
            if (preserveConfirmed) old?.germanSubAvailable else availability?.germanSubAvailable,
            if (preserveConfirmed) old?.germanDubAvailable else availability?.germanDubAvailable, null,
            old?.firstAvailableAt ?: if (available) result.checkedAt.epochSecond else null,
            if (result is ProviderMetadataProbeResult.NotAvailableYet) result.checkedAt.epochSecond else old?.lastUnavailableAt,
            result.checkedAt.epochSecond,
            if (available || preserveConfirmed) null else release.expectedAt?.let {
                de.anisentinel.app.domain.watcher.AvailabilityWatchStrategy.nextCheckAt(it, now.epochSecond, "automatic")
            }, if (available) 0 else (old?.checkAttempt ?: 0) + 1,
            availability?.episodeUrl ?: reference.seriesUrl,
            availability?.evidenceType ?: "STRUCTURED_METADATA_PROBE",
            availability?.evidenceUrl ?: identity?.sourceUrl ?: reference.sourceUrl,
            when (result) {
                is ProviderMetadataProbeResult.CheckFailed -> result.code
                is ProviderMetadataProbeResult.NotAvailableYet -> result.diagnostic
                is ProviderMetadataProbeResult.Available -> null
            }, adapter.adapterId, availability?.availableSince?.epochSecond ?: old?.sourceAvailableAt
        )))
        if (correctLegacyAdnSeasonMapping) {
            dao.updateReleaseStatus(
                release.sourceReleaseId,
                if ((release.expectedAt ?: Long.MIN_VALUE) > now.epochSecond) "SCHEDULED" else "OVERDUE_UNCONFIRMED"
            )
        }
        if (available) {
            ProviderCheckTrace.event(
                release.sourceReleaseId, "AVAILABLE_WRITTEN_TO_ROOM", result.checkedAt,
                "provider=${reference.provider};adapter=${adapter.adapterId}"
            )
            backfillEarlierUnverifiedEpisodes(
                release = release,
                providerId = availability?.providerId ?: adapter.adapterId,
                providerName = reference.provider,
                germanSubAvailable = availability?.germanSubAvailable,
                germanDubAvailable = availability?.germanDubAvailable,
                providerSeriesUrl = identity?.sourceUrl ?: reference.seriesUrl,
                evidenceUrl = availability?.evidenceUrl,
                checkedAt = result.checkedAt
            )
        }
    }

    private suspend fun isExpectedLanguageAvailable(
        releaseId: String,
        language: String?,
        acceptedSources: Set<String>? = null,
        excludedSources: Set<String> = emptySet()
    ): Boolean =
        dao.episodeProviderAvailability(releaseId).any {
            (acceptedSources == null || it.source in acceptedSources) &&
            it.source !in excludedSources &&
            when (language) {
                "GER_SUB" -> it.germanSubAvailable == true
                "GER_DUB" -> it.germanDubAvailable == true
                else -> it.status.startsWith("AVAILABLE_")
            }
        }

    private fun releaseKey(release: de.anisentinel.app.data.local.EpisodeReleaseEntity): String =
        listOf(release.seasonNumber, release.episodeNumber, release.releaseLanguage, release.expectedAt)
            .joinToString("|")

    private suspend fun persistEpisodeState(release: de.anisentinel.app.data.local.EpisodeReleaseEntity, status: String, now: Instant, errorCode: String? = null) {
        val old = dao.episodeAvailability("availability:${release.sourceReleaseId}:unresolved")
        val attempt = (old?.checkAttempt ?: 0) + 1
        dao.upsertEpisodeProviderAvailability(listOf(EpisodeProviderAvailabilityEntity(
            "availability:${release.sourceReleaseId}:unresolved", release.sourceReleaseId, "UNRESOLVED", "",
            release.seasonNumber, release.episodeNumber, status, null, null, null, null,
            if (status == "PROVIDER_EPISODE_NOT_FOUND") now.epochSecond else old?.lastUnavailableAt,
            now.epochSecond, release.expectedAt?.let {
                de.anisentinel.app.domain.watcher.AvailabilityWatchStrategy.nextCheckAt(it, now.epochSecond, "automatic")
            }, attempt,
            null, "JUSTWATCH_EPISODE_QUERY", release.sourceUrl, errorCode,
            "UNOFFICIAL_JUSTWATCH_DIAGNOSTIC"
        )))
        val overdueSeconds = now.epochSecond - (release.expectedAt ?: now.epochSecond)
        dao.updateReleaseStatus(
            release.sourceReleaseId,
            if (status == "CHECKING") "CHECKING"
            else if (overdueSeconds > 0) "OVERDUE_UNCONFIRMED"
            else "PENDING_CONFIRMATION"
        )
    }

    private suspend fun lookupMatchedProvider(
        anime: AnimeEntity, year: Int?, storedId: String?
    ): Pair<JustWatchSourceResult.Success, TitleMatchDecision>? {
        var last: Pair<JustWatchSourceResult.Success, TitleMatchDecision>? = null
        val aliases = JustWatchAliasPolicy.safeAliases(anime)
        for (alias in aliases.take(5)) {
            val lookup = source.lookup(alias, year, "SHOW", null, 0)
            if (lookup !is JustWatchSourceResult.Success) continue
            val decision = storedId?.let { id ->
                lookup.matches.firstOrNull { it.justWatchId == id }?.let(TitleMatchDecision::Unique)
            } ?: JustWatchTitleMatcher.decideExact(aliases, year, "SHOW", lookup.matches)
            last = lookup to decision
            if (decision !is TitleMatchDecision.NoMatch) return last
        }
        return last
    }

    private suspend fun persistCatalogProviderReferences(
        animeId: String, title: JustWatchCatalogTitle, now: Instant
    ) {
        val existing = dao.providerReferences(animeId).associateBy { it.provider.lowercase() }
        (title.providers + title.providerUrls.keys)
            .filter(StreamingProviderPolicy::isStreaming)
            .forEach { provider ->
                dao.upsertProviderReference(ProviderReferenceEntity(
                    animeId, provider, title.providerUrls[provider] ?: existing[provider.lowercase()]?.seriesUrl,
                    "UNOFFICIAL_JUSTWATCH_DIAGNOSTIC", title.justWatchUrl, now.epochSecond,
                    ProviderMarketPolicy.GERMANY
                ))
            }
    }

    private suspend fun persistJustWatchOffer(releaseId: String, season: Int?, episode: Int, language: String?, offer: JustWatchOffer, now: Instant) {
        val id = "availability:$releaseId:${offer.providerId}"
        val old = dao.episodeAvailability(id)
        val germanAudio = offer.audioLanguages.any(::isGerman)
        val germanSubtitles = offer.subtitleLanguages.any(::isGerman)
        val status = when {
            germanAudio && germanSubtitles -> EpisodeAvailabilityStatus.AVAILABLE_GER_SUB_AND_DUB
            germanAudio -> EpisodeAvailabilityStatus.AVAILABLE_GER_DUB
            germanSubtitles -> EpisodeAvailabilityStatus.AVAILABLE_GER_SUB
            offer.audioLanguages.isEmpty() && offer.subtitleLanguages.isEmpty() -> EpisodeAvailabilityStatus.EPISODE_FOUND_LANGUAGE_UNKNOWN
            else -> EpisodeAvailabilityStatus.OFFERS_FOUND_NO_GERMAN_LANGUAGE
        }
        val available = status.name.startsWith("AVAILABLE_")
        val attempt = if (available) 0 else (old?.checkAttempt ?: 0) + 1
        dao.upsertEpisodeProviderAvailability(listOf(EpisodeProviderAvailabilityEntity(
            id, releaseId, offer.providerId, offer.providerName, season, episode, status.name,
            germanSubtitles, germanAudio, offer.monetizationType.name,
            old?.firstAvailableAt ?: if (available) now.epochSecond else null,
            if (available) old?.lastUnavailableAt else now.epochSecond, now.epochSecond,
            null, attempt,
            offer.offerUrl, "JUSTWATCH_EPISODE_OFFER", offer.offerUrl,
            null, "UNOFFICIAL_JUSTWATCH_DIAGNOSTIC")))
    }

    private fun isGerman(code: String): Boolean = code.lowercase().let {
        it == "de" || it == "ger" || it.startsWith("de-") || it.startsWith("de_")
    }

    private fun de.anisentinel.app.domain.provider.JustWatchCatalogTitle.toEntity(internalAnimeId: String?) =
        JustWatchCatalogTitleEntity(
            justWatchId, internalAnimeId, title, releaseYear, contentType,
            genres.sorted().joinToString(","), coverUrl, justWatchUrl,
            providers.sorted().joinToString(","),
            providerUrls.entries.sortedBy { it.key }.joinToString("\n") { "${it.key}\t${it.value}" },
            germanSubAvailable, germanDubAvailable, fetchedAt.epochSecond,
            "UNOFFICIAL_JUSTWATCH_DIAGNOSTIC", popularityRank,
            description, studios.sorted().joinToString("\n")
        )

    private suspend fun persistCheck(
        releaseId: String,
        season: Int?,
        episode: Int,
        language: String?,
        providerName: String,
        providerUrl: String?,
        result: ProviderEpisodeCheckResult,
        now: Instant,
        expectedAt: Long?,
        providerIdOverride: String? = null,
        persistenceSource: String = "DIRECT_PROVIDER_CHECK"
    ) {
        val checked = (result as? ProviderEpisodeCheckResult.Checked)?.availability
        val providerId = providerIdOverride ?: checked?.providerId ?: providerName.ifBlank { "UNRESOLVED" }
        val id = "availability:$releaseId:$providerId"
        val old = dao.episodeAvailability(id)
        val status = EpisodeStatusResolver.resolve(language, result)
        val available = status.name.startsWith("AVAILABLE_")
        val preserveConfirmed = shouldPreserveConfirmedAvailability(old?.status, old?.firstAvailableAt, status.name)
        val persistedStatus = if (preserveConfirmed) requireNotNull(old).status else status.name
        val attempt = if (available) 0 else (old?.checkAttempt ?: 0) + 1
        dao.upsertEpisodeProviderAvailability(listOf(EpisodeProviderAvailabilityEntity(
            id, releaseId, providerId, providerName, season, episode, persistedStatus,
            if (preserveConfirmed) old?.germanSubAvailable else checked?.germanSubAvailable,
            if (preserveConfirmed) old?.germanDubAvailable else checked?.germanDubAvailable, null,
            old?.firstAvailableAt ?: if (available) now.epochSecond else null,
            if (!available && result is ProviderEpisodeCheckResult.Checked) now.epochSecond else old?.lastUnavailableAt,
            now.epochSecond, if (available || preserveConfirmed) null else expectedAt?.let {
                de.anisentinel.app.domain.watcher.AvailabilityWatchStrategy.nextCheckAt(it, now.epochSecond, "automatic")
            }, attempt,
            checked?.episodeUrl ?: providerUrl, checked?.evidenceType ?: "CHECK_FAILED",
            checked?.evidenceUrl ?: providerUrl, (result as? ProviderEpisodeCheckResult.Failed)?.code,
            persistenceSource, checked?.availableSince?.epochSecond ?: old?.sourceAvailableAt)))
        if (available && checked != null) {
            dao.release(releaseId)?.let { release ->
                backfillEarlierUnverifiedEpisodes(
                    release, providerId, providerName,
                    checked.germanSubAvailable, checked.germanDubAvailable,
                    providerUrl, checked.evidenceUrl, checked.checkedAt
                )
            }
        }
    }

    /**
     * A directly confirmed later episode proves catalogue continuity for previously unchecked
     * earlier episodes of the same provider, season and language. Explicit negative/direct rows
     * are never overwritten and the inference remains identifiable in Room.
     */
    private suspend fun backfillEarlierUnverifiedEpisodes(
        release: de.anisentinel.app.data.local.EpisodeReleaseEntity,
        providerId: String,
        providerName: String,
        germanSubAvailable: Boolean?,
        germanDubAvailable: Boolean?,
        providerSeriesUrl: String?,
        evidenceUrl: String?,
        checkedAt: Instant
    ) {
        val currentEpisode = release.episodeNumber ?: return
        val languageConfirmed = when (release.releaseLanguage) {
            "GER_SUB" -> germanSubAvailable == true
            "GER_DUB" -> germanDubAvailable == true
            else -> germanSubAvailable == true || germanDubAvailable == true
        }
        if (!languageConfirmed) return
        dao.episodeReleasesForAnime(release.animeId)
            .filter { older ->
                older.sourceReleaseId != release.sourceReleaseId &&
                    older.seasonNumber == release.seasonNumber &&
                    older.releaseLanguage == release.releaseLanguage &&
                    older.episodeNumber != null && older.episodeNumber < currentEpisode
            }
            .forEach { older ->
                val existing = dao.episodeProviderAvailability(older.sourceReleaseId)
                val hasConclusiveDirectCheck = existing.any { row ->
                    row.source !in setOf("ANIWORLD_CALENDAR_FALLBACK_V15", "UNOFFICIAL_JUSTWATCH_DIAGNOSTIC") &&
                        (row.status.startsWith("AVAILABLE_") || row.status == "NOT_AVAILABLE_YET" ||
                            row.status == "PROVIDER_EPISODE_NOT_FOUND")
                }
                if (hasConclusiveDirectCheck || existing.any { it.status.startsWith("AVAILABLE_") }) return@forEach
                val inferredStatus = when {
                    germanSubAvailable == true && germanDubAvailable == true -> EpisodeAvailabilityStatus.AVAILABLE_GER_SUB_AND_DUB
                    release.releaseLanguage == "GER_DUB" -> EpisodeAvailabilityStatus.AVAILABLE_GER_DUB
                    else -> EpisodeAvailabilityStatus.AVAILABLE_GER_SUB
                }
                dao.upsertEpisodeProviderAvailability(listOf(EpisodeProviderAvailabilityEntity(
                    availabilityId = "availability:${older.sourceReleaseId}:$providerId:inferred",
                    releaseId = older.sourceReleaseId,
                    providerId = providerId,
                    providerName = providerName,
                    seasonNumber = older.seasonNumber,
                    episodeNumber = older.episodeNumber,
                    status = inferredStatus.name,
                    germanSubAvailable = germanSubAvailable,
                    germanDubAvailable = germanDubAvailable,
                    monetizationType = null,
                    firstAvailableAt = checkedAt.epochSecond,
                    lastUnavailableAt = null,
                    lastCheckedAt = checkedAt.epochSecond,
                    nextCheckAt = null,
                    checkAttempt = 0,
                    providerUrl = providerSeriesUrl,
                    evidenceType = "INFERRED_FROM_LATER_PROVIDER_EPISODE",
                    evidenceUrl = evidenceUrl,
                    errorCode = null,
                    source = "INFERRED_FROM_LATER_PROVIDER_EPISODE",
                    sourceAvailableAt = null
                )))
                dao.updateReleaseStatus(older.sourceReleaseId, "AVAILABLE")
            }
    }
}

internal fun shouldPreserveConfirmedAvailability(oldStatus: String?, firstAvailableAt: Long?, newStatus: String): Boolean =
    (oldStatus?.startsWith("AVAILABLE_") == true || firstAvailableAt != null) && !newStatus.startsWith("AVAILABLE_")

internal fun shouldUseAniWorldFallback(
    directAvailable: Boolean,
    directConclusiveNegative: Boolean,
    directFailed: Boolean,
    fallbackAllowed: Boolean
): Boolean = !directAvailable && fallbackAllowed

internal fun providerSyncCandidates(
    due: List<de.anisentinel.app.data.local.EpisodeReleaseEntity>,
    upcoming: List<de.anisentinel.app.data.local.EpisodeReleaseEntity>,
    limit: Int
): List<de.anisentinel.app.data.local.EpisodeReleaseEntity> =
    (due + upcoming).distinctBy { it.animeId }.take(limit)

internal fun sourceValidatedUnique(result: JustWatchSourceResult.Success): TitleMatchDecision.Unique? {
    val candidate = result.matches.singleOrNull() ?: return null
    if (result.offers.none { it.justWatchId == candidate.justWatchId }) return null
    return TitleMatchDecision.Unique(candidate)
}

internal data class ProviderMatchContext(
    val seriesStartYear: Int?,
    val seasonYear: Int?,
    val releaseExpectedYear: Int?,
    val hardYearOrigin: String
)

internal fun providerMatchContext(seasonYear: Int?, expectedAt: Long?, storedSeriesStartYear: Int?): ProviderMatchContext =
    ProviderMatchContext(
        seriesStartYear = storedSeriesStartYear,
        seasonYear = seasonYear,
        releaseExpectedYear = expectedAt?.let(Instant::ofEpochSecond)?.atZone(ZoneOffset.UTC)?.year,
        hardYearOrigin = if (storedSeriesStartYear != null) "STORED_SERIES_START_YEAR" else "NONE"
    )

internal fun providerMatchDiagnostic(
    animeId: String,
    title: String,
    context: ProviderMatchContext,
    candidates: List<JustWatchTitleMatch>,
    result: String
): String = buildString {
    append("animeId=$animeId; title=$title; matchYear=${context.seriesStartYear}; origin=${context.hardYearOrigin}; ")
    append("seasonYear=${context.seasonYear}; releaseExpectedYear=${context.releaseExpectedYear}; result=$result; candidates=")
    append(JustWatchTitleMatcher.rejectionReasons(title, context.seriesStartYear, "SHOW", candidates))
}
