package de.anisentinel.app.data.provider

import de.anisentinel.app.data.local.AniSentinelDao
import de.anisentinel.app.data.local.AnimeEntity
import de.anisentinel.app.data.local.JustWatchCatalogTitleEntity
import de.anisentinel.app.data.local.JustWatchGenreEntity
import de.anisentinel.app.data.local.ProviderReferenceEntity
import de.anisentinel.app.domain.provider.JustWatchCatalogResult
import de.anisentinel.app.domain.provider.JustWatchCatalogSource
import de.anisentinel.app.domain.provider.JustWatchCatalogTitle
import de.anisentinel.app.domain.provider.StreamingProviderPolicy
import java.time.Instant
import java.text.Normalizer

class JustWatchCatalogRepository(
    private val dao: AniSentinelDao,
    private val source: JustWatchCatalogSource
) {
    companion object {
        const val FULL_PROVIDER_SOURCE = "JUSTWATCH_DE_FULL_OFFERS_V3"
    }
    fun observeGenres() = dao.observeJustWatchGenres()
    fun observeKnownAnimeTitles() = dao.observeKnownAnimeJustWatchCatalogTitles()
    fun observeAllCachedTitles() = dao.observeJustWatchCatalogTitles()

    suspend fun enrichUpcoming(
        animeId: String,
        aliases: Iterable<String>,
        year: Int?,
        format: String?,
        seasonNumber: Int?
    ): UpcomingJustWatchEnrichment? {
        val normalizedAliases = aliases.map(String::trim).filter(String::isNotBlank)
            .distinctBy(JustWatchUpcomingMatchPolicy::normalize)
        val cachedEntity = dao.justWatchCatalogTitleForAnime(animeId)
        val cached = cachedEntity?.takeIf {
            JustWatchUpcomingMatchPolicy.isSafeCandidate(
                normalizedAliases, year, contentType = if (format.equals("MOVIE", true)) "MOVIE" else "SHOW",
                seasonNumber, it.title, it.releaseYear, it.contentType
            )
        }?.let {
            UpcomingJustWatchEnrichment(it.justWatchId, it.title, it.providers.split(',').filter(String::isNotBlank).toSet(), it.justWatchUrl)
        }
        if (cached != null && Instant.now().epochSecond - (cachedEntity?.fetchedAt ?: 0) < 86_400) return cached
        val contentType = if (format.equals("MOVIE", true)) "MOVIE" else "SHOW"
        for (alias in normalizedAliases.take(6)) {
            val result = source.search(query = alias, contentTypes = setOf(contentType), first = 10)
            if (result !is JustWatchCatalogResult.Success) continue
            val selected = JustWatchUpcomingMatchPolicy.uniqueCandidate(
                aliases = normalizedAliases, query = alias, year = year,
                contentType = contentType, seasonNumber = seasonNumber, candidates = result.titles
            ) ?: continue
            persistSearchResults(listOf(selected), forcedAnimeId = animeId)
            // JustWatch establishes provider availability and contributes aliases. It
            // must not replace the canonical work title (a shorter parent-series match
            // would otherwise turn a spin-off into a different anime).
            return UpcomingJustWatchEnrichment(selected.justWatchId, selected.title, selected.providers, selected.justWatchUrl)
        }
        return cached
    }

    suspend fun refreshGenres(): JustWatchCatalogResult {
        val result = source.genres()
        if (result is JustWatchCatalogResult.Success && result.genres.isNotEmpty()) {
            val now = Instant.now().epochSecond
            dao.upsertJustWatchGenres(result.genres.map {
                JustWatchGenreEntity(it.id, it.label, now, "UNOFFICIAL_JUSTWATCH_DIAGNOSTIC")
            })
        }
        return result
    }

    suspend fun search(query: String?, genreIds: Set<String> = emptySet()): JustWatchCatalogResult {
        // Explicit global searches cover the full German catalog. Genre filters
        // are supplied only by Discover.
        val result = source.search(query, genreIds)
        if (result is JustWatchCatalogResult.Success && result.titles.isNotEmpty()) {
            persistSearchResults(result.titles)
        }
        return result
    }

    suspend fun backfillMetadata(animeId: String): JustWatchCatalogResult {
        val anime = dao.anime(animeId) ?: return JustWatchCatalogResult.Failed("ANIME_NOT_FOUND", false)
        val aliases = JustWatchAliasPolicy.safeAliases(anime)
        val storedMatch = dao.justWatchMatches(animeId)
            .firstOrNull { it.status == "MATCHED" && !it.justWatchId.isNullOrBlank() }
        val stableId = storedMatch?.justWatchId
            ?: dao.justWatchCatalogTitleForAnime(animeId)?.justWatchId
        val selected = if (stableId != null) {
            val direct = source.title(stableId)
            val directTitle = (direct as? JustWatchCatalogResult.Success)?.titles
                ?.singleOrNull { it.justWatchId == stableId }
            if (directTitle != null && directTitle.providers.isNotEmpty()) directTitle
            else {
                // A node lookup can omit show-level offers although the same DE title
                // has offers in catalog search. Never switch to a different identity.
                var matchingSearchTitle: JustWatchCatalogTitle? = null
                for (alias in aliases.take(5)) {
                    val search = source.searchTitleAliases(alias, first = 30)
                    val sameId = (search as? JustWatchCatalogResult.Success)?.titles
                        ?.filter { it.justWatchId == stableId }?.distinctBy { it.justWatchId }
                        ?.singleOrNull()
                    if (sameId != null && sameId.providers.isNotEmpty()) {
                        matchingSearchTitle = sameId
                        break
                    }
                }
                when {
                    directTitle != null && matchingSearchTitle != null -> directTitle.copy(
                        providers = directTitle.providers + matchingSearchTitle.providers,
                        providerUrls = directTitle.providerUrls + matchingSearchTitle.providerUrls
                    )
                    matchingSearchTitle != null -> matchingSearchTitle
                    directTitle != null -> directTitle
                    direct !is JustWatchCatalogResult.Success -> return direct
                    else -> null
                }
            }
        } else {
            var candidate: JustWatchCatalogTitle? = null
            var lookupFailure: JustWatchCatalogResult.Failed? = null
            for (alias in aliases.take(5)) {
                val result = source.searchTitleAliases(query = alias, first = 30)
                if (result is JustWatchCatalogResult.Failed) {
                    lookupFailure = result
                    if (result.code == "HTTP_429") return result
                    continue
                }
                if (result !is JustWatchCatalogResult.Success) continue
                val show = JustWatchMetadataMatchPolicy.uniqueCandidate(
                    aliases, storedMatch?.releaseYear, "SHOW", result.titles
                )
                val movie = JustWatchMetadataMatchPolicy.uniqueCandidate(
                    aliases, storedMatch?.releaseYear, "MOVIE", result.titles
                )
                candidate = if (show == null || movie == null || show.justWatchId == movie.justWatchId)
                    show ?: movie else null
                if (candidate != null) break
            }
            if (candidate == null && lookupFailure != null) return lookupFailure
            candidate
        } ?: return JustWatchCatalogResult.Failed("METADATA_MATCH_NOT_UNIQUE", false)
        persistSearchResults(listOf(selected), forcedAnimeId = animeId)
        selected.description?.takeIf(String::isNotBlank)?.let {
            dao.updateAnimeDescription(animeId, it, Instant.now().epochSecond)
        }
        return JustWatchCatalogResult.Success(titles = listOf(selected))
    }

    private suspend fun persistSearchResults(titles: List<JustWatchCatalogTitle>, forcedAnimeId: String? = null) {
        val now = Instant.now().epochSecond
        val existing = dao.allAnime()
        fun canonicalMatch(title: JustWatchCatalogTitle): AnimeEntity? {
            val key = normalize(title.title)
            val matches = existing.filter { anime ->
                listOfNotNull(anime.titleGerman, anime.titleEnglish, anime.titleRomaji, anime.titleNative)
                    .any { normalize(it) == key } &&
                    (title.releaseYear == null || anime.seasonYear == null || title.releaseYear == anime.seasonYear)
            }
            return matches.filterNot { it.id.startsWith("justwatch:") }.singleOrNull()
                ?: matches.singleOrNull()
        }
        val identified = if (forcedAnimeId != null) emptyList() else titles.map { title ->
            title to (canonicalMatch(title) ?: AnimeEntity(
                id = "justwatch:${title.justWatchId}", anilistId = null, anisearchId = null,
                titleGerman = title.title, titleEnglish = null, titleRomaji = null, titleNative = null,
                description = "", coverUrl = title.coverUrl, bannerUrl = null, season = null,
                seasonYear = title.releaseYear, totalEpisodes = null, updatedAt = now,
                nextAiringAt = null, nextEpisode = null, sourceUpdatedAt = title.fetchedAt.epochSecond,
                cachedAt = now
            ))
        }
        val anime = identified.map { it.second }.distinctBy { it.id }
        val idByTitle = identified.associate { normalize(it.first.title) to it.second.id }
        if (anime.isNotEmpty()) dao.upsertAnime(anime)
        dao.upsertJustWatchCatalogTitles(titles.map { title ->
            title.toEntity(forcedAnimeId ?: idByTitle[normalize(title.title)])
        })
        titles.forEach { title ->
            val animeId = forcedAnimeId ?: idByTitle[normalize(title.title)] ?: return@forEach
            val existingReferences = dao.providerReferences(animeId).associateBy { it.provider.lowercase() }
            (title.providers + title.providerUrls.keys)
                .filter(StreamingProviderPolicy::isStreaming)
                .forEach { provider ->
                val url = title.providerUrls.entries.firstOrNull { it.key.equals(provider, true) }?.value
                    ?: existingReferences[provider.lowercase()]?.seriesUrl
                dao.upsertProviderReference(ProviderReferenceEntity(
                    animeId, provider, url, "UNOFFICIAL_JUSTWATCH_DIAGNOSTIC",
                    title.justWatchUrl, title.fetchedAt.epochSecond,
                    de.anisentinel.app.domain.provider.ProviderMarketPolicy.GERMANY
                ))
            }
        }
    }

    private fun JustWatchCatalogTitle.toEntity(internalAnimeId: String?) = JustWatchCatalogTitleEntity(
        justWatchId, internalAnimeId, title, releaseYear, contentType,
        MetadataTextNormalizer.normalizeGenres(genres).joinToString(","), coverUrl, justWatchUrl,
        providers.sorted().joinToString(","),
        providerUrls.entries.sortedBy { it.key }.joinToString("\n") { "${it.key}\t${it.value}" },
        germanSubAvailable, germanDubAvailable, fetchedAt.epochSecond,
        FULL_PROVIDER_SOURCE, popularityRank,
        MetadataTextNormalizer.decode(description), studios.mapNotNull(MetadataTextNormalizer::decode).sorted().joinToString("\n"),
        MetadataTextNormalizer.decode(descriptionOriginal), descriptionOriginalLanguage, descriptionGermanSource
    )

    private fun normalize(value: String) = Normalizer.normalize(value.lowercase(), Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "")
        .replace(Regex("[^a-z0-9]+"), "")
}

data class UpcomingJustWatchEnrichment(
    val justWatchId: String,
    val germanTitle: String,
    val providers: Set<String>,
    val justWatchUrl: String?
)

object JustWatchUpcomingMatchPolicy {
    fun uniqueCandidate(
        aliases: Iterable<String>, query: String, year: Int?, contentType: String,
        seasonNumber: Int?, candidates: List<JustWatchCatalogTitle>
    ): JustWatchCatalogTitle? {
        val aliasKeys = aliases.map(::normalize).filter(String::isNotBlank).toSet()
        val queryKey = normalize(query)
        val compatible = candidates.filter { candidate ->
            candidate.contentType.equals(contentType, true) &&
                (year == null || candidate.releaseYear == null || kotlin.math.abs(year - candidate.releaseYear) <= 1) &&
                !installmentConflict(seasonNumber, candidate.title)
        }.distinctBy { it.justWatchId }
        val exact = compatible.filter { normalize(it.title) in aliasKeys }
        if (exact.size == 1) return exact.single()
        // A translated result cannot be verified by its title alone. Accept a singleton only
        // when both sides explicitly identify the same installment; this rejects unrelated
        // singleton search results such as Clevatess for Apothecary Diaries Season 3.
        return compatible.singleOrNull()?.takeIf {
            queryKey in aliasKeys && seasonNumber != null && installmentNumber(it.title) == seasonNumber
        }
    }

    fun isSafeCandidate(
        aliases: Iterable<String>, year: Int?, contentType: String, seasonNumber: Int?,
        candidateTitle: String, candidateYear: Int?, candidateContentType: String
    ): Boolean {
        if (!candidateContentType.equals(contentType, true)) return false
        if (year != null && candidateYear != null && kotlin.math.abs(year - candidateYear) > 1) return false
        if (normalize(candidateTitle) in aliases.map(::normalize).toSet()) return true
        return seasonNumber != null && installmentNumber(candidateTitle) == seasonNumber
    }

    fun normalize(value: String): String = Normalizer.normalize(value, Normalizer.Form.NFKC)
        .lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim().replace(Regex("\\s+"), " ")

    private fun installmentConflict(expected: Int?, candidate: String): Boolean {
        if (expected == null) return false
        val actual = installmentNumber(candidate)
        return actual != null && actual != expected
    }

    private fun installmentNumber(candidate: String): Int? = listOf(
            Regex("(?i)(?:season|staffel)\\s*(\\d+)"),
            Regex("(?i)(\\d+)(?:st|nd|rd|th)\\s+season"), Regex("第\\s*(\\d+)\\s*期")
        ).firstNotNullOfOrNull { it.find(candidate)?.groupValues?.getOrNull(1)?.toIntOrNull() }
}

object JustWatchMetadataMatchPolicy {
    fun uniqueCandidate(
        aliases: Iterable<String>, year: Int?, contentType: String,
        candidates: List<JustWatchCatalogTitle>
    ): JustWatchCatalogTitle? {
        val keys = aliases.map(::normalizeValue).filter(String::isNotBlank).toSet()
        return candidates.filter { candidate ->
            normalizeValue(candidate.title) in keys &&
                candidate.contentType.equals(contentType, true) &&
                (year == null || candidate.releaseYear == null || candidate.releaseYear == year)
        }.distinctBy { it.justWatchId }.singleOrNull()
    }

    fun uniqueCandidate(
        title: String,
        year: Int?,
        contentType: String,
        candidates: List<JustWatchCatalogTitle>
    ): JustWatchCatalogTitle? {
        return uniqueCandidate(listOf(title), year, contentType, candidates)
    }

    private fun normalizeValue(value: String) = Normalizer.normalize(value.lowercase(), Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "")
        .replace(Regex("[^\\p{L}\\p{N}]+"), "")
}

object JustWatchAliasPolicy {
    fun safeAliases(anime: AnimeEntity): List<String> {
        val primary = anime.titleGerman
        return (listOf(primary) + listOfNotNull(anime.titleEnglish, anime.titleRomaji, anime.titleNative))
            .map(String::trim).filter(String::isNotBlank)
            .filter { it == primary || !CrunchyrollSeriesIdentityPolicy.isBroaderAlias(primary, it) }
            .distinctBy(JustWatchUpcomingMatchPolicy::normalize)
    }
}
