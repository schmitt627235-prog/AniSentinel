package de.anisentinel.app.data.provider

import de.anisentinel.app.data.local.AniSentinelDao
import de.anisentinel.app.data.local.EpisodeReleaseEntity
import de.anisentinel.app.data.local.ProviderSeasonMappingEntity
import de.anisentinel.app.data.local.ReleaseSourceReferenceEntity
import java.net.URI
import java.text.Normalizer
import java.time.Clock
import org.jsoup.Jsoup

/** Only episode cards exposed by the public German Disney+ title page are imported. */
internal object DisneyPlusPublicCatalogParser {
    data class Episode(val season: Int, val number: Int, val title: String)
    data class Catalog(val id: String, val title: String, val url: String, val episodes: List<Episode>)

    private val card = Regex("^(?:thumbnail\\s*[-–]\\s*)?S(\\d{1,3}):F(\\d{1,4})\\s+(.+)$", RegexOption.IGNORE_CASE)
    private val entity = Regex("(?:entity-|/)([0-9a-f]{8}-[0-9a-f-]{27,36})(?:[/?#]|$)", RegexOption.IGNORE_CASE)

    fun parse(body: String, finalUrl: String, aliases: Set<String>): Catalog? {
        val uri = runCatching { URI(finalUrl) }.getOrNull() ?: return null
        if (uri.scheme != "https" || uri.host !in setOf("www.disneyplus.com", "disneyplus.com") ||
            !uri.path.startsWith("/de-de/")) return null
        val id = entity.find(uri.path)?.groupValues?.get(1)?.lowercase() ?: return null
        val document = Jsoup.parse(body, finalUrl)
        val title = document.selectFirst("h1")?.text()?.trim().orEmpty()
        if (title.isBlank() || normalize(title) !in aliases.map(::normalize).toSet()) return null
        val episodes = document.select("img[alt]").mapNotNull { image ->
            val match = card.matchEntire(image.attr("alt").trim()) ?: return@mapNotNull null
            val season = match.groupValues[1].toIntOrNull() ?: return@mapNotNull null
            val number = match.groupValues[2].toIntOrNull() ?: return@mapNotNull null
            if (season < 1 || number < 1) return@mapNotNull null
            Episode(season, number, match.groupValues[3].trim())
        }.filter { it.title.isNotBlank() }.distinctBy { it.season to it.number }
        if (episodes.isEmpty()) return null
        return Catalog(id, title, finalUrl, episodes)
    }

    private fun normalize(value: String): String = Normalizer.normalize(value.lowercase(), Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "").replace(Regex("[^a-z0-9]+"), " ").trim()
}

class DisneyPlusCatalogImporter(
    private val dao: AniSentinelDao,
    private val transport: ProviderMetadataTransport = PublicProviderMetadataTransport(),
    private val clock: Clock = Clock.systemUTC()
) {
    suspend fun importFromOfficialPage(animeId: String, url: String, aliases: Set<String>): HistoricalImportResult {
        val uri = runCatching { URI(url) }.getOrNull()
        if (uri?.scheme != "https" || uri.host !in setOf("www.disneyplus.com", "disneyplus.com"))
            return HistoricalImportResult.Failed("DISNEY_PLUS_REFERENCE_INVALID")
        val response = runCatching { transport.get(url, mapOf("Accept-Language" to "de-DE,de;q=0.9")) }
            .getOrElse { return HistoricalImportResult.Failed("DISNEY_PLUS_PUBLIC_PAGE_FAILED") }
        if (response.status !in 200..299) return HistoricalImportResult.Failed("DISNEY_PLUS_HTTP_${response.status}")
        val catalog = DisneyPlusPublicCatalogParser.parse(response.body, response.finalUrl, aliases)
            ?: return HistoricalImportResult.Failed("DISNEY_PLUS_CATALOG_NOT_CONFIRMED")
        val previous = dao.episodeReleasesForAnime(animeId).count {
            it.isHistoricalImport && it.provider.equals("Disney+", true)
        }
        if (catalog.episodes.size < previous) return HistoricalImportResult.Failed("DISNEY_PLUS_PUBLIC_CATALOG_SHRANK")
        val now = clock.instant().epochSecond
        val source = "DISNEY_PLUS_PUBLIC_PAGE_PARTIAL"
        val releases = catalog.episodes.map { episode ->
            EpisodeReleaseEntity(
                "disney-history:$animeId:${catalog.id}:s${episode.season}:e${episode.number}",
                animeId, episode.number, episode.title, null, "Disney+", source,
                catalog.url, catalog.url, now, episode.season,
                releaseStatus = "CATALOGUED", isHistoricalImport = true,
                releaseTimePrecision = "UNKNOWN",
                historicalSourcePriority = HistoricalSourcePolicy.PROVIDER_EPISODE
            )
        }
        val refs = releases.map { release ->
            ReleaseSourceReferenceEntity(
                "disney-ref:${release.sourceReleaseId}", release.sourceReleaseId,
                source, catalog.id, catalog.url, now
            )
        }
        val mappings = catalog.episodes.map { it.season }.distinct().map { season ->
            ProviderSeasonMappingEntity(
                animeId, season, "Disney+", season, catalog.id, season.toString(),
                catalog.url, "DE", true, now, "Staffel $season", catalog.id
            )
        }
        dao.replaceHistoricalProviderCatalogIfSeriesChanged(
            animeId, "Disney+", catalog.id, releases, refs, emptyList(), mappings
        )
        return HistoricalImportResult.Success(catalog.episodes.size, releases.size, 0)
    }
}
