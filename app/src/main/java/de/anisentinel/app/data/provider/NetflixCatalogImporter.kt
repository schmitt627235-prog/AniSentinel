package de.anisentinel.app.data.provider

import de.anisentinel.app.data.local.AniSentinelDao
import de.anisentinel.app.data.local.EpisodeReleaseEntity
import de.anisentinel.app.data.local.ProviderSeasonMappingEntity
import de.anisentinel.app.data.local.ReleaseSourceReferenceEntity
import java.net.URI
import java.text.Normalizer
import java.time.Clock
import org.json.JSONObject
import org.jsoup.Jsoup

/** Parses only Netflix's publicly embedded title/season/episode metadata, never playback data. */
internal object NetflixPublicCatalogParser {
    data class Episode(val season: Int, val number: Int, val id: String, val title: String)
    data class Catalog(val id: String, val url: String, val episodes: List<Episode>, val complete: Boolean)

    fun parse(body: String, finalUrl: String, aliases: Set<String>): Catalog? {
        val uri = runCatching { URI(finalUrl) }.getOrNull() ?: return null
        if (uri.scheme != "https" || uri.host !in setOf("www.netflix.com", "netflix.com") ||
            !uri.path.matches(Regex("/(?:de/)?title/\\d{5,12}"))) return null
        val id = uri.path.substringAfterLast('/')
        val script = Jsoup.parse(body).select("script").firstOrNull {
            it.data().contains("netflix.reactContext.models.graphql = JSON.parse('")
        }?.data() ?: return null
        val start = script.indexOf("JSON.parse('") + "JSON.parse('".length
        val end = script.lastIndexOf("');")
        if (start < "JSON.parse('".length || end <= start) return null
        val raw = decodeJsString(script.substring(start, end))
        val data = runCatching { JSONObject(raw).getJSONObject("data") }.getOrNull() ?: return null
        val show = data.optJSONObject("Show:{\"videoId\":$id}") ?: return null
        if (normalize(show.optString("title")) !in aliases.map(::normalize).toSet()) return null
        val seasons = show.optJSONObject("seasons") ?: return null
        val seasonEdges = seasons.optJSONArray("edges") ?: return null
        val parsed = mutableListOf<Episode>()
        var complete = !seasons.optJSONObject("pageInfo").hasNextPage()
        for (index in 0 until seasonEdges.length()) {
            val ref = seasonEdges.optJSONObject(index)?.optJSONObject("node")?.optString("__ref") ?: continue
            val season = data.optJSONObject(ref) ?: continue
            val seasonNumber = Regex("(?:Staffel|Season)\\s*(\\d+)", RegexOption.IGNORE_CASE)
                .find(season.optString("title"))?.groupValues?.get(1)?.toIntOrNull() ?: continue
            val episodeConnection = season.optJSONObject("episodes") ?: continue
            if (episodeConnection.optJSONObject("pageInfo").hasNextPage()) complete = false
            val edges = episodeConnection.optJSONArray("edges") ?: continue
            for (episodeIndex in 0 until edges.length()) {
                val episodeRef = edges.optJSONObject(episodeIndex)?.optJSONObject("node")?.optString("__ref") ?: continue
                val episode = data.optJSONObject(episodeRef) ?: continue
                val number = episode.optInt("number")
                val episodeId = episode.optLong("videoId").toString()
                val title = episode.optString("title").trim()
                if (number > 0 && episodeId.matches(Regex("\\d{5,12}")) && title.isNotBlank())
                    parsed += Episode(seasonNumber, number, episodeId, title)
            }
        }
        if (parsed.isEmpty()) return null
        return Catalog(id, finalUrl, parsed.distinctBy { it.season to it.number }, complete)
    }

    private fun JSONObject?.hasNextPage() = this?.optBoolean("hasNextPage", true) ?: true

    private fun decodeJsString(value: String): String = buildString(value.length) {
        var index = 0
        while (index < value.length) {
            val current = value[index++]
            if (current != '\\' || index >= value.length) { append(current); continue }
            when (val escaped = value[index++]) {
                'n' -> append('\n')
                'r' -> append('\r')
                't' -> append('\t')
                'u' -> {
                    val hex = value.substring(index, (index + 4).coerceAtMost(value.length))
                    val code = hex.takeIf { it.length == 4 }?.toIntOrNull(16)
                    if (code != null) { append(code.toChar()); index += 4 }
                    else append("\\u")
                }
                else -> append(escaped)
            }
        }
    }

    private fun normalize(value: String): String = Normalizer.normalize(value.lowercase(), Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "").replace(Regex("[^a-z0-9]+"), " ").trim()
}

class NetflixCatalogImporter(
    private val dao: AniSentinelDao,
    private val transport: ProviderMetadataTransport = PublicProviderMetadataTransport(),
    private val clock: Clock = Clock.systemUTC()
) {
    suspend fun importFromOfficialPage(animeId: String, url: String, aliases: Set<String>): HistoricalImportResult {
        val uri = runCatching { URI(url) }.getOrNull()
        if (uri?.scheme != "https" || uri.host !in setOf("www.netflix.com", "netflix.com"))
            return HistoricalImportResult.Failed("NETFLIX_REFERENCE_INVALID")
        val response = runCatching { transport.get(url, mapOf("Accept-Language" to "de-DE,de;q=0.9")) }
            .getOrElse { return HistoricalImportResult.Failed("NETFLIX_PUBLIC_PAGE_FAILED") }
        if (response.status !in 200..299) return HistoricalImportResult.Failed("NETFLIX_HTTP_${response.status}")
        val catalog = NetflixPublicCatalogParser.parse(response.body, response.finalUrl, aliases)
            ?: return HistoricalImportResult.Failed("NETFLIX_CATALOG_NOT_CONFIRMED")
        val previous = dao.episodeReleasesForAnime(animeId).count {
            it.isHistoricalImport && it.provider.equals("Netflix", true)
        }
        if (catalog.episodes.size < previous) return HistoricalImportResult.Failed("NETFLIX_PUBLIC_CATALOG_SHRANK")
        val now = clock.instant().epochSecond
        val source = "NETFLIX_PUBLIC_PAGE_${if (catalog.complete) "COMPLETE" else "PARTIAL"}"
        val releases = catalog.episodes.map { episode ->
            EpisodeReleaseEntity(
                "netflix-history:$animeId:${catalog.id}:s${episode.season}:e${episode.number}:${episode.id}",
                animeId, episode.number, episode.title, null, "Netflix", source,
                catalog.url, catalog.url, now, episode.season,
                releaseStatus = "CATALOGUED", isHistoricalImport = true,
                releaseTimePrecision = "UNKNOWN",
                historicalSourcePriority = HistoricalSourcePolicy.PROVIDER_EPISODE
            )
        }
        val refs = releases.zip(catalog.episodes).map { (release, episode) ->
            ReleaseSourceReferenceEntity("netflix-ref:${release.sourceReleaseId}",
                release.sourceReleaseId, source, episode.id, catalog.url, now)
        }
        val mappings = catalog.episodes.map { it.season }.distinct().map { season ->
            ProviderSeasonMappingEntity(
                animeId, season, "Netflix", season, catalog.id, season.toString(),
                catalog.url, "DE", true, now, "Staffel $season", catalog.id
            )
        }
        dao.replaceHistoricalProviderCatalogIfSeriesChanged(
            animeId, "Netflix", catalog.id, releases, refs, emptyList(), mappings
        )
        return HistoricalImportResult.Success(catalog.episodes.size, releases.size, 0)
    }
}
