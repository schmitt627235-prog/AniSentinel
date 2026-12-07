package de.anisentinel.app.data.provider

import de.anisentinel.app.data.local.AniSentinelDao
import de.anisentinel.app.data.local.EpisodeReleaseEntity
import de.anisentinel.app.data.local.ProviderSeasonMappingEntity
import de.anisentinel.app.data.local.ReleaseSourceReferenceEntity
import java.net.URI
import java.net.URLEncoder
import java.text.Normalizer
import java.time.Clock
import org.jsoup.Jsoup

/** Reads only Prime Video's public ANIVERSE offer and currently rendered episode cards. */
internal object AniversePublicCatalogParser {
    data class Episode(val season: Int, val number: Int, val title: String)
    data class Catalog(val id: String, val url: String, val episodes: List<Episode>)

    fun candidates(searchPage: String, aliases: Set<String>): List<String> = Jsoup.parse(searchPage)
        .select("article[data-card-title]")
        .filter { card ->
            val title = normalize(card.attr("data-card-title"))
            aliases.map(::normalize).any { alias ->
                alias.isNotBlank() && (title == alias || title.startsWith("$alias ") || alias.startsWith("$title "))
            }
        }
        .mapNotNull { it.selectFirst("a[href*=/detail/]")?.attr("href") }
        .mapNotNull { Regex("/detail/([A-Z0-9]{10,32})", RegexOption.IGNORE_CASE)
            .find(it)?.groupValues?.get(1)?.uppercase() }
        .distinct().take(64)

    /** Wider search is safe only with a JustWatch GTI: parse() still verifies the exact ANIVERSE offer. */
    fun fallbackCandidates(searchPage: String): List<String> = Jsoup.parse(searchPage)
        .select("article[data-card-title] a[href*=/detail/]")
        .mapNotNull { Regex("/detail/([A-Z0-9]{10,32})", RegexOption.IGNORE_CASE)
            .find(it.attr("href"))?.groupValues?.get(1)?.uppercase() }
        .distinct().take(64)

    fun parse(body: String, finalUrl: String, aliases: Set<String>, expectedGti: String?): Catalog? {
        val uri = runCatching { URI(finalUrl) }.getOrNull() ?: return null
        if (uri.scheme != "https" || uri.host !in setOf("www.primevideo.com", "primevideo.com")) return null
        val id = Regex("/detail/([A-Z0-9]{10,32})", RegexOption.IGNORE_CASE)
            .find(uri.path)?.groupValues?.get(1)?.uppercase() ?: return null
        val document = Jsoup.parse(body, finalUrl)
        val title = document.selectFirst("h1 img[alt]")?.attr("alt")
            ?: document.selectFirst("meta[property=og:title]")?.attr("content")
            ?: return null
        if (expectedGti == null && normalize(title) !in aliases.map(::normalize)) return null
        // A general Prime offer, channel logo or unrelated recommendation is not evidence.
        val offer = Regex("benefitId=aniversede.{0,1500}?cGTI=amzn1\\.dv\\.gti\\.([0-9a-f-]{36})", RegexOption.IGNORE_CASE)
            .findAll(body).map { it.groupValues[1] }.toSet()
        if (offer.isEmpty() || expectedGti != null && expectedGti !in offer) return null
        val season = Regex("Staffel\\s+(\\d+)", RegexOption.IGNORE_CASE)
            .find(document.title())?.groupValues?.get(1)?.toIntOrNull() ?: return null
        val episodes = document.select("[data-automation-id^=ep-title-episode-] h3")
            .mapNotNull { card ->
                val match = Regex("^(\\d+)\\.\\s*(.+)$").matchEntire(card.text().trim()) ?: return@mapNotNull null
                Episode(season, match.groupValues[1].toInt(), match.groupValues[2].trim())
            }.filter { it.number > 0 && it.title.isNotBlank() }.distinctBy { it.season to it.number }
        return episodes.takeIf { it.isNotEmpty() }?.let { Catalog(id, finalUrl, it) }
    }

    private fun normalize(value: String): String = Normalizer.normalize(value.lowercase(), Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "").replace(Regex("[^a-z0-9]+"), " ").trim()
}

class AniverseCatalogImporter(
    private val dao: AniSentinelDao,
    private val transport: ProviderMetadataTransport = PublicProviderMetadataTransport(),
    private val clock: Clock = Clock.systemUTC()
) {
    private val publicPageHeaders = mapOf(
        "User-Agent" to "Mozilla/5.0",
        "Accept" to "text/html",
        "Accept-Language" to "de-DE,de;q=0.9"
    )

    suspend fun importFromOfficialPage(animeId: String, reference: String, aliases: Set<String>): HistoricalImportResult {
        val uri = runCatching { URI(reference) }.getOrNull()
        if (uri?.scheme != "https" || uri.host !in setOf("watch.amazon.de", "www.primevideo.com", "primevideo.com"))
            return HistoricalImportResult.Failed("ANIVERSE_REFERENCE_INVALID")
        val gti = Regex("(?:[?&]gti=|/detail/)(?:amzn1\\.dv\\.gti\\.)?([0-9a-f-]{36})", RegexOption.IGNORE_CASE)
            .find(reference)?.groupValues?.get(1)?.lowercase()
        val direct = Regex("/detail/([A-Z0-9]{10,32})", RegexOption.IGNORE_CASE)
            .find(uri.path)?.groupValues?.get(1)?.uppercase()
        var searchLength = 0
        val candidateIds = if (direct != null) listOf(direct) else {
            val titles = aliases.filter(String::isNotBlank).distinct().take(8)
            if (titles.isEmpty()) return HistoricalImportResult.Failed("ANIVERSE_TITLE_MISSING")
            val ids = linkedSetOf<String>()
            val fallbackIds = linkedSetOf<String>()
            for (title in titles) {
                val searchUrl = "https://www.primevideo.com/-/de/search?ie=UTF8&ref_=atv_nb_sug&phrase=${URLEncoder.encode(title, "UTF-8")}"
                val search = runCatching { transport.get(searchUrl, publicPageHeaders) }.getOrNull() ?: continue
                if (search.status !in 200..299) continue
                searchLength += search.body.length
                ids += AniversePublicCatalogParser.candidates(search.body, aliases)
                if (gti != null) fallbackIds += AniversePublicCatalogParser.fallbackCandidates(search.body)
                if (ids.size >= 64) break
            }
            (ids + fallbackIds).take(64)
        }
        if (candidateIds.isEmpty()) return HistoricalImportResult.Failed("ANIVERSE_SEARCH_NO_CANDIDATES_$searchLength")
        var catalog: AniversePublicCatalogParser.Catalog? = null
        var detailDiagnostic = "NO_RESPONSE"
        var matchingOfferPages = 0
        var episodeCardPages = 0
        var matchingOfferWithCards = 0
        for (id in candidateIds) {
            val url = "https://www.primevideo.com/-/de/detail/$id"
            val response = runCatching { transport.get(url, publicPageHeaders) }.getOrNull() ?: continue
            detailDiagnostic = "${response.status}_${response.body.length}_${response.contentType?.substringBefore(';')}_${response.body.contains("ep-title-episode-")}_${response.body.contains("benefitId=aniversede")}_${gti != null && response.body.contains(gti, true)}"
            if (response.status !in 200..299) continue
            val hasMatchingOffer = gti != null && Regex(
                "benefitId=aniversede.{0,1500}?cGTI=amzn1\\.dv\\.gti\\.${Regex.escape(gti)}",
                RegexOption.IGNORE_CASE
            ).containsMatchIn(response.body)
            val hasCards = response.body.contains("ep-title-episode-")
            if (hasMatchingOffer) matchingOfferPages++
            if (hasCards) episodeCardPages++
            if (hasMatchingOffer && hasCards) matchingOfferWithCards++
            catalog = AniversePublicCatalogParser.parse(response.body, response.finalUrl, aliases, gti)
            if (catalog != null) break
        }
        catalog ?: return HistoricalImportResult.Failed(
            "ANIVERSE_PUBLIC_CATALOG_NOT_CONFIRMED_${candidateIds.size}_o${matchingOfferPages}_e${episodeCardPages}_b${matchingOfferWithCards}_$detailDiagnostic"
        )
        val previous = dao.episodeReleasesForAnime(animeId).count { it.isHistoricalImport && it.provider?.contains("ANIVERSE", true) == true }
        if (catalog.episodes.size < previous) return HistoricalImportResult.Failed("ANIVERSE_PUBLIC_CATALOG_SHRANK")
        val now = clock.instant().epochSecond
        val source = "ANIVERSE_PUBLIC_PAGE_PARTIAL"
        val releases = catalog.episodes.map { episode ->
            EpisodeReleaseEntity("aniverse-history:$animeId:${catalog.id}:s${episode.season}:e${episode.number}",
                animeId, episode.number, episode.title, null, "ANIVERSE Amazon Channel", source,
                catalog.url, catalog.url, now, episode.season, releaseStatus = "CATALOGUED",
                isHistoricalImport = true, releaseTimePrecision = "UNKNOWN",
                historicalSourcePriority = HistoricalSourcePolicy.PROVIDER_EPISODE)
        }
        val refs = releases.map { ReleaseSourceReferenceEntity("aniverse-ref:${it.sourceReleaseId}",
            it.sourceReleaseId, source, catalog.id, catalog.url, now) }
        val mappings = catalog.episodes.map { it.season }.distinct().map { season ->
            ProviderSeasonMappingEntity(animeId, season, "ANIVERSE Amazon Channel", season, catalog.id, season.toString(),
                catalog.url, "DE", true, now, "Staffel $season", catalog.id)
        }
        dao.replaceHistoricalProviderCatalogIfSeriesChanged(animeId, "ANIVERSE Amazon Channel", catalog.id, releases, refs, emptyList(), mappings)
        return HistoricalImportResult.Success(catalog.episodes.size, releases.size, 0)
    }
}
