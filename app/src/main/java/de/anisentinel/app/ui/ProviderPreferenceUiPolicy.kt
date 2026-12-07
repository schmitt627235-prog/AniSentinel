package de.anisentinel.app.ui

import de.anisentinel.app.data.local.ProviderSeasonMappingEntity
import de.anisentinel.app.data.local.ProviderReferenceEntity
import de.anisentinel.app.data.local.EpisodeReleaseEntity

/** Keeps preference controls limited to providers verified for German availability. */
object ProviderPreferenceUiPolicy {
    data class ConfirmedProviderLink(val provider: String, val url: String)

    /** A JustWatch reference is a navigation target, not episode or subscription evidence. */
    fun confirmedProviderLinks(references: List<ProviderReferenceEntity>): List<ConfirmedProviderLink> =
        references.asSequence().mapNotNull { reference ->
            if (reference.providerMarket != "DE") return@mapNotNull null
            val provider = selectableReference(reference.provider) ?: return@mapNotNull null
            val url = reference.seriesUrl ?: return@mapNotNull null
            val uri = runCatching { java.net.URI(url) }.getOrNull() ?: return@mapNotNull null
            if (uri.scheme != "https" || uri.userInfo != null) return@mapNotNull null
            val host = uri.host?.lowercase() ?: return@mapNotNull null
            val allowed = when (provider) {
                "Crunchyroll" -> host == "www.crunchyroll.com" || host == "crunchyroll.com"
                "ADN" -> host == "animationdigitalnetwork.com" || host == "www.animationdigitalnetwork.com"
                "Netflix" -> host == "www.netflix.com" || host == "netflix.com"
                "Disney+" -> host == "www.disneyplus.com" || host == "disneyplus.com"
                "ANIVERSE", "ANIVERSE Amazon Channel" -> host == "watch.amazon.de" || host == "www.primevideo.com"
                "AKIBA PASS" -> host == "www.akibapass.tv" || host == "akibapass.tv"
                "Apple TV" -> host == "tv.apple.com"
                else -> false
            }
            if (allowed) ConfirmedProviderLink(provider, url) else null
        }.distinctBy { it.provider to it.url }.toList()

    data class EpisodeCard(
        val seasonNumber: Int,
        val number: Int,
        val identityKey: String,
        val releases: List<EpisodeReleaseEntity>
    )

    /** Catalog identity stays separate until a provider-independent episode match is proven. */
    fun confirmedEpisodeCards(releases: List<EpisodeReleaseEntity>): List<EpisodeCard> =
        releases.asSequence()
            .filter { it.isHistoricalImport && it.episodeNumber != null && !it.provider.isNullOrBlank() }
            .groupBy { release ->
                val title = java.text.Normalizer.normalize(
                    release.episodeTitle.orEmpty().lowercase(), java.text.Normalizer.Form.NFKD
                ).replace(Regex("\\p{M}+"), "")
                    .replace(Regex("[^a-z0-9]+"), " ").trim()
                val identity = title.takeIf { it.length >= 4 } ?: release.sourceReleaseId
                // Source IDs retain the provider's raw season (e.g. s1) even when
                // a confirmed canonical mapping displays this content as S32.
                val seasonMarker = Regex(":s\\d+:e\\d+:").find(release.sourceReleaseId)
                val catalogPrefix = seasonMarker?.let { release.sourceReleaseId.substring(0, it.range.first) }
                    ?: release.sourceReleaseId
                val episodeDestination = release.providerUrl?.takeIf { it.startsWith("https://") }
                    ?: release.sourceReleaseId
                "${release.animeId}|${release.provider}|$catalogPrefix|${release.seasonNumber}|${release.episodeNumber}|$identity|$episodeDestination"
            }
            .map { (key, rows) -> EpisodeCard(
                rows.first().seasonNumber ?: 1, requireNotNull(rows.first().episodeNumber), key, rows
            ) }
            .sortedWith(compareBy<EpisodeCard> { it.seasonNumber }.thenBy { it.number }.thenBy { it.identityKey })
    data class CatalogSeason(
        val provider: String,
        val catalogId: String,
        val seasonNumber: Int,
        val label: String?
    ) {
        val key: String = "$provider|$catalogId|$seasonNumber"
    }

    fun catalogSeasonsForProvider(
        provider: String?,
        mappings: List<ProviderSeasonMappingEntity>
    ): List<CatalogSeason> = mappings.asSequence()
        .filter {
            it.available && it.region.equals("DE", ignoreCase = true) &&
                (provider == null || canonicalName(it.provider).equals(provider, ignoreCase = true))
        }
        .map {
            CatalogSeason(
                provider = canonicalName(it.provider),
                catalogId = it.providerCatalogId,
                seasonNumber = it.canonicalSeasonNumber,
                label = it.providerSeasonLabel
            )
        }
        .filter { it.seasonNumber > 0 }
        .distinctBy { it.key }
        .sortedWith(compareBy<CatalogSeason> { it.provider.lowercase() }
            .thenBy { it.catalogId.lowercase() }.thenBy { it.seasonNumber })
        .toList()

    /** Automatic mode keeps every provider catalogue and its own season key. */
    fun automaticUnionSeasons(mappings: List<ProviderSeasonMappingEntity>): List<CatalogSeason> =
        catalogSeasonsForProvider(null, mappings)

    fun seasonsForProvider(
        provider: String?,
        canonicalSeasons: List<Int>,
        mappings: List<ProviderSeasonMappingEntity>,
        releases: List<EpisodeReleaseEntity>,
        confirmedProviders: List<String> = emptyList()
    ): List<Int> {
        val mapped = mappings.asSequence()
            .filter {
                it.available && it.region.equals("DE", ignoreCase = true) &&
                    (provider == null || canonicalName(it.provider).equals(provider, ignoreCase = true))
            }
            .map { it.canonicalSeasonNumber }
        val catalogued = releases.asSequence()
            .filter {
                it.isHistoricalImport && !it.provider.isNullOrBlank() &&
                    (provider == null || canonicalName(it.provider.orEmpty()).equals(provider, ignoreCase = true))
            }
            .mapNotNull { it.seasonNumber }
        val probeCandidates = if (confirmedProviders.any { confirmed ->
                episodeProbeSupported(confirmed) &&
                    (provider == null || canonicalName(confirmed).equals(provider, true))
            }) releases.asSequence()
                .filter { !it.isHistoricalImport && it.episodeNumber != null }
                .map { it.seasonNumber ?: 1 }
            else emptySequence()
        return (mapped + catalogued + probeCandidates)
            .filter { it > 0 }
            .distinct()
            .sorted()
            .toList()
    }

    fun releasesForProviderSeason(
        releases: List<EpisodeReleaseEntity>,
        seasonNumber: Int,
        provider: String?,
        providerCatalogId: String? = null
    ): List<EpisodeReleaseEntity> = releases.filter { release ->
        (release.seasonNumber ?: 1) == seasonNumber &&
            release.isHistoricalImport && !release.provider.isNullOrBlank() &&
            (provider == null || canonicalName(release.provider.orEmpty()).equals(provider, ignoreCase = true)) &&
            (providerCatalogId == null || releaseBelongsToCatalog(release, providerCatalogId))
    }

    /** Calendar releases are episode candidates, never provider-native catalogue evidence. */
    fun episodeCandidatesForProviderSeason(
        releases: List<EpisodeReleaseEntity>,
        seasonNumber: Int,
        provider: String?,
        confirmedProviders: List<String>
    ): List<EpisodeReleaseEntity> {
        if (confirmedProviders.none { confirmed ->
                episodeProbeSupported(confirmed) &&
                    (provider == null || canonicalName(confirmed).equals(provider, true))
            }) return emptyList()
        return releases.filter {
            !it.isHistoricalImport && it.episodeNumber != null &&
                (it.seasonNumber ?: 1) == seasonNumber
        }
    }

    fun episodeCandidateCards(releases: List<EpisodeReleaseEntity>): List<EpisodeCard> =
        releases.filter { it.episodeNumber != null }
            .groupBy { (it.seasonNumber ?: 1) to requireNotNull(it.episodeNumber) }
            .map { (key, rows) -> EpisodeCard(key.first, key.second,
                "release-candidate:${rows.first().animeId}:${key.first}:${key.second}", rows) }
            .sortedWith(compareBy<EpisodeCard> { it.seasonNumber }.thenBy { it.number })

    fun episodeProbeSupported(provider: String): Boolean = when (canonicalName(provider)) {
        "Netflix", "Disney+", "ANIVERSE", "ANIVERSE Amazon Channel" -> true
        else -> false
    }

    internal fun releaseBelongsToCatalog(release: EpisodeReleaseEntity, catalogId: String): Boolean =
        release.sourceReleaseId.contains(":$catalogId:", ignoreCase = true) ||
            release.sourceUrl?.contains(catalogId, ignoreCase = true) == true

    fun episodeCatalogRows(
        releases: List<EpisodeReleaseEntity>,
        useHistoricalEpisodes: Boolean
    ): List<EpisodeReleaseEntity> = releases.filter { release ->
        useHistoricalEpisodes || release.isHistoricalImport ||
            (!release.sourceReleaseId.startsWith("crunchyroll-history:") &&
                !release.sourceReleaseId.startsWith("adn-history:"))
    }

    /** An undated provider catalogue row may be shown only with direct positive evidence. */
    fun isVisibleCatalogEpisode(release: EpisodeReleaseEntity, now: Long): Boolean =
        (release.expectedAt != null && release.expectedAt <= now) ||
            (release.isHistoricalImport && release.expectedAt == null &&
                (release.releaseStatus.startsWith("AVAILABLE") ||
                    (release.releaseStatus == "CATALOGUED" && release.metadataSource in setOf(
                        "DISNEY_PLUS_PUBLIC_PAGE_PARTIAL",
                        "NETFLIX_PUBLIC_PAGE_PARTIAL", "NETFLIX_PUBLIC_PAGE_COMPLETE",
                        "ANIVERSE_PUBLIC_PAGE_PARTIAL",
                        "APPLE_TV_PUBLIC_PAGE_PARTIAL", "APPLE_TV_PUBLIC_PAGE_COMPLETE"
                    ))))

    fun providersForSeason(
        seasonNumber: Int,
        mappings: List<ProviderSeasonMappingEntity>
    ): List<String> = mappings
        .filter {
            it.canonicalSeasonNumber == seasonNumber &&
                it.region.equals("DE", ignoreCase = true) &&
                it.available
        }
        .map { canonicalName(it.provider) }
        .distinctBy(::normalize)
        .sortedBy(::normalize)

    fun providersForAnime(
        mappings: List<ProviderSeasonMappingEntity>,
        references: List<ProviderReferenceEntity> = emptyList()
    ): List<String> = (mappings
        .filter { it.region.equals("DE", ignoreCase = true) && it.available }
        .map { canonicalName(it.provider) } + references.mapNotNull { selectableReference(it.provider) })
        .distinctBy(::normalize)
        .sortedBy(::normalize)

    fun isInvalidSeasonPreference(
        preference: String?,
        seasonNumber: Int,
        mappings: List<ProviderSeasonMappingEntity>
    ): Boolean = preference != null && providersForSeason(seasonNumber, mappings)
        .none { normalize(it) == normalize(preference) }

    fun isInvalidAnimePreference(
        preference: String?,
        mappings: List<ProviderSeasonMappingEntity>,
        references: List<ProviderReferenceEntity> = emptyList()
    ): Boolean = preference != null && providersForAnime(mappings, references)
        .none { normalize(it) == normalize(preference) }

    /** Providers with an implemented public metadata path are selectable for every title. */
    fun selectableReference(provider: String): String? = when {
        provider.contains("Crunchyroll", true) -> "Crunchyroll"
        provider.equals("ADN", true) || provider.contains("Animation Digital Network", true) &&
            !provider.contains("Amazon", true) -> "ADN"
        provider.contains("Netflix", true) -> "Netflix"
        provider.contains("Disney", true) -> "Disney+"
        provider.contains("Aniverse", true) -> if (provider.contains("Amazon", true))
            "ANIVERSE Amazon Channel" else "ANIVERSE"
        provider.contains("Akiba", true) -> "AKIBA PASS"
        provider.equals("Apple TV", true) || provider.equals("Apple TV Store", true) -> "Apple TV"
        else -> null
    }

    fun canonicalName(provider: String): String = selectableReference(provider) ?: provider

    private fun normalize(value: String) = value.trim().lowercase()
        .replace(" amazon channel", "")
        .replace(Regex("[^a-z0-9]+"), "")
}
