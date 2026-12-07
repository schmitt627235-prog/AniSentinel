package de.anisentinel.app.data.release

import android.content.Context
import android.util.Log
import de.anisentinel.app.data.local.AnimeEntity
import de.anisentinel.app.data.local.AniSentinelDao
import de.anisentinel.app.data.local.EpisodeReleaseEntity
import de.anisentinel.app.data.local.ReleaseScheduleHistoryEntity
import de.anisentinel.app.data.local.ReleasePostponementEntity
import de.anisentinel.app.data.local.ReleaseSourceReferenceEntity
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.security.MessageDigest
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.MonthDay
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import org.json.JSONObject

data class AniWorldCalendarEntry(
    val title: String,
    val normalizedTitle: String,
    val seasonNumber: Int?,
    val episodeNumber: Int?,
    val listedAt: Instant,
    val releaseAt: Instant,
    val adjustmentMinutes: Int = -10,
    val originalTimeWasEndOfDayMarker: Boolean,
    val releaseLanguage: String,
    val externalId: String?,
    val coverUrl: String?,
    val sourceUrl: String,
    val fetchedAt: Instant
)

data class AniWorldScheduleChange(
    val title: String,
    val normalizedTitle: String,
    val seasonNumber: Int?,
    val episodeNumber: Int?,
    val previousDate: LocalDate?,
    val revisedDate: LocalDate?,
    val releaseType: String?,
    val reason: String?,
    val direction: String,
    val sourceUrl: String,
    val evidenceUrl: String?,
    val detectedAt: Instant,
    val relativeDelayMinutes: Int? = null
)

fun normalizeAnimeTitle(value: String): String = value.lowercase(Locale.GERMAN)
    .replace(Regex("\\b(2nd|second)\\s+season\\b"), "staffel2")
    .replace(Regex("\\bseason\\s*(\\d+)\\b"), "staffel$1")
    .replace(Regex("\\bstaffel\\s*(\\d+)\\b"), "staffel$1")
    .replace(Regex("[^a-z0-9äöüß]+"), "")

internal fun aniWorldLanguageMatches(changeType: String?, releaseLanguage: String?): Boolean =
    when (changeType?.uppercase()) {
        "SUB" -> releaseLanguage == "GER_SUB"
        "DUB" -> releaseLanguage == "GER_DUB"
        "SUB+DUB", "DUB+SUB" -> releaseLanguage in setOf("GER_SUB", "GER_DUB")
        else -> false
    }

internal fun aniWorldAnimeSlug(href: String): String? {
    val uri = runCatching { URI(AniWorldCalendarParser.CALENDAR_URL).resolve(href) }.getOrNull()
        ?: return null
    if (uri.scheme != "https" || !uri.host.equals("aniworld.to", ignoreCase = true)) return null
    val path = uri.path ?: return null
    if (!path.startsWith("/anime/")) return null
    return path.removePrefix("/anime/").removePrefix("stream/").substringBefore('/')
        .takeIf { it.matches(Regex("[a-z0-9][a-z0-9-]*")) && it != "stream" }
}

internal data class AniWorldV2CalendarCard(
    val date: LocalDate,
    val title: String,
    val slug: String,
    val season: Int,
    val episode: Int,
    val time: LocalTime,
    val language: String,
    val coverUrl: String?,
    val url: String,
    val released: Boolean
)

internal fun parseAniWorldV2Calendar(json: String): List<AniWorldV2CalendarCard> {
    val schedule = JSONObject(json)
    return schedule.keys().asSequence().flatMap { day ->
        val date = runCatching { LocalDate.parse(day) }.getOrNull()
        val entries = schedule.optJSONArray(day)
        if (date == null || entries == null) return@flatMap emptySequence()
        (0 until entries.length()).asSequence().mapNotNull { index ->
            val entry = entries.optJSONObject(index) ?: return@mapNotNull null
            val title = entry.optString("title").trim().takeIf(String::isNotBlank) ?: return@mapNotNull null
            val href = entry.optString("url")
            val slug = aniWorldAnimeSlug(href) ?: return@mapNotNull null
            val season = entry.optInt("season", -1).takeIf { it >= 0 } ?: return@mapNotNull null
            val episode = entry.optInt("episode").takeIf { it > 0 } ?: return@mapNotNull null
            val time = runCatching { LocalTime.parse(entry.optString("time")) }
                .getOrNull() ?: return@mapNotNull null
            val language = when {
                entry.optString("subtitle_lang") == "de" -> "GER_SUB"
                entry.isNull("subtitle_lang") && entry.optString("audio_lang") == "de" -> "GER_DUB"
                else -> return@mapNotNull null
            }
            val base = URI(AniWorldCalendarParser.CALENDAR_URL)
            val coverUrl = runCatching { base.resolve(entry.optString("cover_url")).toString() }
                .getOrNull()?.takeIf { it.startsWith("https://aniworld.to/media/images/") }
            val url = base.resolve(href)
            val released = entry.optBoolean("released") &&
                url.path == "/anime/$slug/staffel-$season/episode-$episode"
            AniWorldV2CalendarCard(date, title, slug, season, episode, time, language, coverUrl, url.toString(), released)
        }
    }.toList()
}

class AniWorldCalendarParser {
    fun parse(html: String, fetchedAt: Instant, zoneId: ZoneId): List<AniWorldCalendarEntry> {

        val parsed = if (html.trimStart().startsWith("{")) {
            parseAniWorldV2Calendar(html).map { card ->
                val listed = card.date.atTime(card.time).atZone(zoneId).toInstant()
                AniWorldCalendarEntry(
                    title = card.title,
                    normalizedTitle = normalizeAnimeTitle(card.title),
                    seasonNumber = card.season,
                    episodeNumber = card.episode,
                    listedAt = listed,
                    releaseAt = listed.minusSeconds(10 * 60L),
                    originalTimeWasEndOfDayMarker = card.time == LocalTime.of(23, 59),
                    releaseLanguage = card.language,
                    externalId = card.slug,
                    coverUrl = card.coverUrl,
                    sourceUrl = CALENDAR_URL,
                    fetchedAt = fetchedAt
                )
            }
        } else Jsoup.parse(html, CALENDAR_URL).select("section.calendarList").flatMap { section ->
            val dateText = section.selectFirst("h3")?.text().orEmpty()
            val date = DATE.find(dateText)?.value?.let {
                runCatching { LocalDate.parse(it, DateTimeFormatter.ofPattern("dd.MM.uuuu")) }
                    .getOrElse { error ->
                        Log.w("AniWorldCalendar", "Skipping invalid calendar date: $it", error)
                        null
                    }
            } ?: return@flatMap emptyList()
            section.select("div.seriesListContainer > div").mapNotNull { card ->
                try {
                val title = card.selectFirst("h3.seriesTitle")?.text()?.trim().orEmpty()
                val href = card.selectFirst("h3.seriesTitle a[href*=/anime/stream/], a[href*=/anime/stream/]")
                    ?.attr("href")
                val small = card.select("small").map { it.ownText().trim() }
                val seasonEpisode = SEASON_EPISODE.find(small.joinToString(" "))
                    ?: return@mapNotNull null
                val timeMatch = TIME.find(small.joinToString(" ")) ?: return@mapNotNull null
                val flagPaths = card.select("img.flag").flatMap { image ->
                    listOf(image.attr("data-src"), image.attr("src"))
                }
                val releaseLanguage = when {
                    flagPaths.any { Regex("(?:^|/)german\\.svg$", RegexOption.IGNORE_CASE).containsMatchIn(it) } -> "GER_DUB"
                    // AniWorld marks German dubs explicitly. Every calendar entry without
                    // that dub marker is the German-subtitled release track.
                    else -> "GER_SUB"
                }
                if (title.isBlank()) return@mapNotNull null
                val coverImage = card.selectFirst("img[alt$=Cover], img[data-src*=/cover/]")
                val coverUrl = coverImage?.let { image ->
                    val candidate = image.attr("data-src").ifBlank { image.attr("src") }
                    if (candidate.startsWith("data:")) null else java.net.URI(CALENDAR_URL).resolve(candidate).toString()
                }?.takeIf { it.startsWith("https://aniworld.to/public/img/cover/") }
                val time = LocalTime.of(timeMatch.groupValues[1].toInt(), timeMatch.groupValues[2].toInt())
                val listed = LocalDateTime.of(date, time).atZone(zoneId).toInstant()
                AniWorldCalendarEntry(
                    title = title,
                    normalizedTitle = normalizeAnimeTitle(title),
                    seasonNumber = seasonEpisode.groupValues[1].toInt(),
                    episodeNumber = seasonEpisode.groupValues[2].toInt(),
                    listedAt = listed,
                    releaseAt = listed.minusSeconds(10 * 60L),
                    originalTimeWasEndOfDayMarker = time == LocalTime.of(23, 59),
                    releaseLanguage = releaseLanguage,
                    externalId = href?.substringAfter("/anime/stream/")?.substringBefore('/')?.takeIf(String::isNotBlank),
                    coverUrl = coverUrl,
                    sourceUrl = CALENDAR_URL,
                    fetchedAt = fetchedAt
                )
                } catch (error: RuntimeException) {
                    Log.w("AniWorldCalendar", "Skipping malformed calendar entry", error)
                    null
                }
            }
        }
        return parsed.distinctBy {
            listOf(it.normalizedTitle, it.seasonNumber, it.episodeNumber, it.releaseAt.epochSecond, it.releaseLanguage)
        }
    }

    companion object {
        const val CALENDAR_URL = "https://aniworld.to/animekalender"
        internal const val CALENDAR_API_URL = "https://aniworld.to/api/calendar?v=1"
        private val DATE = Regex("\\d{2}\\.\\d{2}\\.\\d{4}")
        private val SEASON_EPISODE = Regex("S(\\d{1,3})E(\\d{1,4})", RegexOption.IGNORE_CASE)
        private val TIME = Regex("(\\d{1,2}):(\\d{2})\\s*Uhr", RegexOption.IGNORE_CASE)
    }
}

class AniWorldScheduleChangeParser {
    fun parse(
        html: String,
        now: Instant,
        zoneId: ZoneId,
        sourceUrl: String = CHANGES_URL
    ): List<AniWorldScheduleChange> {
        val document = Jsoup.parse(html, sourceUrl)
        val v2Body = document.selectFirst(".faq-question > .small")
        val paragraph = v2Body ?: document.selectFirst("article.supportFAQArticle p") ?: return emptyList()
        val lines = paragraph.html().split(Regex("(?i)<br\\s*/?>"))
            .map { Jsoup.parseBodyFragment(it).text().trim() }
        val evidenceLinks = paragraph.select("a[href]").associateBy({ it.text() }, { it.absUrl("href") })
        var title: String? = null
        var titleReleaseType: String? = null
        var season: Int? = null
        var episode: Int? = null
        val result = mutableListOf<AniWorldScheduleChange>()
        lines.forEachIndexed { index, line ->
            when {
                line.startsWith("⚠") || line.startsWith("🚨") -> {
                    titleReleaseType = Regex("\\[(Sub\\+Dub|Dub\\+Sub|Sub|Dub)]\\s*$", RegexOption.IGNORE_CASE)
                        .find(line)?.groupValues?.get(1)?.replaceFirstChar(Char::uppercase)
                    title = line.replace(Regex("^[⚠️🚨ℹ\\s]+"), "")
                        .replace(Regex("\\s*\\[(Sub\\+Dub|Dub\\+Sub|Sub|Dub)]\\s*$", RegexOption.IGNORE_CASE), "").trim()
                    season = null; episode = null
                }
                SEASON.containsMatchIn(line) -> {
                    if (v2Body != null && SEASON.find(line.trimStart('•', ' '))?.range?.first == 0) {
                        val preceding = lines.take(index).lastOrNull(String::isNotBlank).orEmpty()
                        if (!preceding.startsWith("⚠") && !preceding.startsWith("🚨")) {
                            title = preceding.takeIf { it.isNotBlank() && !it.startsWith("-") }
                            titleReleaseType = null
                        }
                    }
                    val match = SEASON.find(line)!!
                    season = match.groupValues[1].toIntOrNull()
                    episode = match.groupValues.getOrNull(2)?.toIntOrNull()
                    titleReleaseType = Regex("\\((Sub\\+Dub|Dub\\+Sub|Sub|Dub)\\)", RegexOption.IGNORE_CASE)
                        .find(line)?.groupValues?.get(1)?.replaceFirstChar(Char::uppercase)
                        ?: titleReleaseType
                }
                CHANGE.find(line) != null && title != null -> {
                    val match = CHANGE.find(line)!!
                    val revisedToken = match.groupValues[3]
                    run {
                        val directionToken = match.groupValues[2]
                        val previous = resolveDate(match.groupValues[1], now, zoneId)
                        val relativeDelayMinutes = Regex("(\\d+)\\s*min", RegexOption.IGNORE_CASE)
                            .find(revisedToken)?.groupValues?.get(1)?.toIntOrNull()
                        val parsedRevised = revisedToken.takeUnless { it == "?" || relativeDelayMinutes != null }
                            ?.let { resolveDate(it, now, zoneId) }
                        // A downward postponement cannot end before its original date. AniWorld
                        // occasionally omits the changed month (for example 27.08 -> 03.08 although
                        // the linked evidence says 03.09). Preserve the day and advance the month
                        // until the direction is chronologically plausible.
                        val revised = if (
                            directionToken != "▲" && revisedToken.count(Char::isDigit) == 4 && previous != null && parsedRevised != null && parsedRevised < previous
                        ) generateSequence(parsedRevised) { it.plusMonths(1) }
                            .first { !it.isBefore(previous) }
                        else parsedRevised
                        val type = Regex("\\((Sub\\+Dub|Dub\\+Sub|Sub|Dub)\\)", RegexOption.IGNORE_CASE).find(line)
                            ?.groupValues?.get(1)?.replaceFirstChar(Char::uppercase) ?: titleReleaseType ?: "Sub"
                        val following = lines.drop(index + 1).takeWhile { it.isNotBlank() && !it.startsWith("-") && !it.startsWith("⚠") && !it.startsWith("🚨") && !it.startsWith("📅") }
                        val reason = following.firstOrNull { !it.startsWith("http") }
                        val evidence = following.firstNotNullOfOrNull { evidenceLinks[it] ?: it.takeIf { v -> v.startsWith("https://") } }
                        result += AniWorldScheduleChange(
                            title!!, normalizeAnimeTitle(title!!), season, episode, previous, revised,
                            type, reason, if (directionToken == "▲") "EARLIER" else "DELAYED",
                            sourceUrl, evidence, now, relativeDelayMinutes
                        )
                    }
                }
            }
        }
        return result.distinctBy { listOf(it.normalizedTitle, it.seasonNumber, it.episodeNumber, it.previousDate, it.revisedDate, it.releaseType) }
    }

    private fun resolveDate(value: String, now: Instant, zoneId: ZoneId): LocalDate? {
        val parts = value.trimEnd('.').split('.')
        if (parts.size < 2) return null
        val monthDay = runCatching { MonthDay.of(parts[1].toInt(), parts[0].toInt()) }.getOrNull() ?: return null
        if (parts.size == 3) {
            return runCatching { LocalDate.of(parts[2].toInt(), monthDay.month, monthDay.dayOfMonth) }.getOrNull()
        }
        val today = now.atZone(zoneId).toLocalDate()
        return (today.year - 1..today.year + 1).map { monthDay.atYear(it) }
            .minByOrNull { kotlin.math.abs(java.time.temporal.ChronoUnit.DAYS.between(today, it)) }
    }

    companion object {
        const val CHANGES_URL = "https://aniworld.to/support/frage/anime-verschiebungen"
        private val SEASON = Regex("S(\\d{1,3})(?:\\s*E(\\d{1,4}))?", RegexOption.IGNORE_CASE)
        private val CHANGE = Regex(
            "(\\d{2}\\.\\d{2}(?:\\.\\d{4})?\\.?)\\s*([▼▲►])\\s*(\\d{2}\\.\\d{2}(?:\\.\\d{4})?\\.?|\\?|vsl\\s+ca\\.?\\s+\\d+\\s*min(?:uten)?\\s+später)",
            RegexOption.IGNORE_CASE
        )
    }
}

sealed interface AniWorldFetchResult {
    data class Success(val html: String, val fetchedAt: Instant, val fromCache: Boolean) : AniWorldFetchResult
    data class Failure(val diagnostic: String) : AniWorldFetchResult
}

class AniWorldHttpTransport(
    context: Context,
    private val clock: Clock = Clock.systemUTC(),
    private val loader: (suspend (String) -> Pair<Int, String>)? = null
) {
    private val cache = File(context.cacheDir, "aniworld-html").apply { mkdirs() }
    suspend fun fetch(url: String, forceRefresh: Boolean = false): AniWorldFetchResult {
        if (url !in ALLOWED_URLS && !FAQ_URL.matches(url)) return AniWorldFetchResult.Failure("ANIWORLD_URL_REJECTED")
        val file = File(cache, url.hash())
        val cacheLifetimeMillis = if (forceRefresh) 5 * 60 * 1000L else 30 * 60 * 1000L
        if (file.isFile && clock.millis() - file.lastModified() < cacheLifetimeMillis) {
            runCatching { file.readText() }.getOrNull()?.takeIf(String::isNotBlank)?.let { cached ->
                Log.i("AniWorldHttp", "CACHE url=$url bytes=${cached.length}")
                return AniWorldFetchResult.Success(cached, Instant.ofEpochMilli(file.lastModified()), true)
            }
        }
        return mutex.withLock {
            val response = runCatching { loader?.invoke(url) ?: load(url) }.getOrElse {
                return@withLock AniWorldFetchResult.Failure("ANIWORLD_NETWORK:${it.javaClass.simpleName}")
            }
            Log.i("AniWorldHttp", "HTTP ${response.first} url=$url bytes=${response.second.length}")
            if (response.first !in 200..299 || response.second.isBlank()) {
                AniWorldFetchResult.Failure("ANIWORLD_HTTP_${response.first}")
            } else {
                file.writeText(response.second)
                AniWorldFetchResult.Success(response.second, clock.instant(), false)
            }
        }
    }

    private fun String.hash() = MessageDigest.getInstance("SHA-256").digest(toByteArray())
        .joinToString("") { "%02x".format(it) }

    private suspend fun load(url: String): Pair<Int, String> = withContext(Dispatchers.IO) {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 15_000; connection.readTimeout = 25_000
            connection.setRequestProperty("User-Agent", "AniSentinel-DIAGNOSETEST/0.10.0 (Android; limited public release-calendar check; no login)")
            connection.setRequestProperty("Accept", if (url == AniWorldCalendarParser.CALENDAR_API_URL) "application/json" else "text/html")
            val code = connection.responseCode
            code to (if (code in 200..299) connection.inputStream else connection.errorStream)
                ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
        } finally { connection.disconnect() }
    }

    companion object {
        private val mutex = Mutex()
        internal const val HOME_URL = "https://aniworld.to/"
        internal val FAQ_URL = Regex("https://aniworld\\.to/faqs/[0-9]+-animeverschiebungen(?:-[a-z0-9-]+)?")
        private val ALLOWED_URLS = setOf(HOME_URL, AniWorldCalendarParser.CALENDAR_API_URL, AniWorldScheduleChangeParser.CHANGES_URL)
    }
}

sealed interface AniWorldSyncResult {
    data class Success(val received: Int, val stored: Int, val changed: Int = 0) : AniWorldSyncResult
    data class Failure(val diagnostic: String) : AniWorldSyncResult
}

class AniWorldReleaseRepository(
    private val dao: AniSentinelDao,
    private val transport: AniWorldHttpTransport,
    private val zoneId: ZoneId = ZoneId.systemDefault(),
    private val clock: Clock = Clock.systemUTC()
) {
    suspend fun syncCalendar(
        start: LocalDate, endExclusive: LocalDate, forceRefresh: Boolean = false
    ): AniWorldSyncResult {
        // Repair identities produced by the former broad anchor selector even when
        // the network refresh itself is currently unavailable.
        dao.repairMalformedAniWorldEpisodeIdentities()
        val response = transport.fetch(AniWorldCalendarParser.CALENDAR_API_URL, forceRefresh)
        if (response !is AniWorldFetchResult.Success) return AniWorldSyncResult.Failure((response as AniWorldFetchResult.Failure).diagnostic)
        val all = runCatching { AniWorldCalendarParser().parse(response.html, response.fetchedAt, zoneId) }
            .getOrElse { return AniWorldSyncResult.Failure("ANIWORLD_CALENDAR_PARSE:${it.javaClass.simpleName}") }
        if (all.isEmpty()) return AniWorldSyncResult.Failure("ANIWORLD_CALENDAR_EMPTY")
        val entries = all.filter { it.releaseAt.atZone(zoneId).toLocalDate() >= start && it.releaseAt.atZone(zoneId).toLocalDate() < endExclusive }
        // The public page is a rolling window. A request for an older month must not erase
        // locally preserved history merely because that month is no longer on the page.
        if (entries.isEmpty()) return AniWorldSyncResult.Success(all.size, 0)
        val existing = dao.allAnime()
        val now = clock.instant().epochSecond
        val animeByKey = existing.groupBy { normalizeAnimeTitle(it.titleGerman.ifBlank { it.titleEnglish ?: it.titleRomaji.orEmpty() }) }
        val matchedEntries = entries.map { entry ->
            val matches = animeByKey[entry.normalizedTitle].orEmpty()
            val id = matches.singleOrNull()?.id ?: "aniworld:${entry.externalId ?: entry.normalizedTitle}"
            val row = matches.singleOrNull()?.let { existingAnime ->
                existingAnime.copy(coverUrl = entry.coverUrl ?: existingAnime.coverUrl, updatedAt = now)
            } ?: AnimeEntity(id, null, null, entry.title, null, null, null, "", entry.coverUrl, null, null, null, null, now)
            entry to row
        }
        val anime = matchedEntries.map { it.second }.distinctBy { it.id }
        val releases = matchedEntries.map { (entry, matchedAnime) ->
            val releaseId = "aniworld:${entry.externalId ?: entry.normalizedTitle}:s${entry.seasonNumber}:e${entry.episodeNumber}:${entry.releaseAt.epochSecond}"
            EpisodeReleaseEntity("$releaseId:${entry.releaseLanguage.lowercase()}", matchedAnime.id, entry.episodeNumber, null, entry.releaseAt.epochSecond,
                null, "ANIWORLD_CALENDAR", entry.sourceUrl, null, entry.fetchedAt.epochSecond,
                entry.seasonNumber, entry.listedAt.epochSecond, entry.adjustmentMinutes,
                entry.originalTimeWasEndOfDayMarker, "SCHEDULED", entry.releaseLanguage)
        }
        val refs = releases.zip(entries).map { (release, entry) ->
            ReleaseSourceReferenceEntity("${release.sourceReleaseId}:aniworld", release.sourceReleaseId,
                "ANIWORLD_CALENDAR", entry.externalId, entry.sourceUrl, entry.fetchedAt.epochSecond)
        }
        val firstCovered = all.minOf { it.releaseAt.atZone(zoneId).toLocalDate() }
        val lastCoveredExclusive = all.maxOf { it.releaseAt.atZone(zoneId).toLocalDate() }.plusDays(1)
        val from = maxOf(start, firstCovered).atStartOfDay(zoneId).toEpochSecond()
        val until = minOf(endExclusive, lastCoveredExclusive).atStartOfDay(zoneId).toEpochSecond()
        dao.replaceAniWorldReleaseRange(from, until, anime, releases, refs, now)
        dao.repairMalformedAniWorldEpisodeIdentities()
        return AniWorldSyncResult.Success(all.size, releases.size)
    }

    suspend fun syncScheduleChanges(): AniWorldSyncResult {
        val home = transport.fetch(AniWorldHttpTransport.HOME_URL)
        val sourceUrl = (home as? AniWorldFetchResult.Success)?.let {
            Jsoup.parse(it.html, AniWorldHttpTransport.HOME_URL).select("a[href*=/faqs/]")
                .firstNotNullOfOrNull { link ->
                    link.absUrl("href").takeIf { url -> AniWorldHttpTransport.FAQ_URL.matches(url) }
                }
        } ?: AniWorldScheduleChangeParser.CHANGES_URL
        val response = transport.fetch(sourceUrl)
        if (response !is AniWorldFetchResult.Success) return AniWorldSyncResult.Failure((response as AniWorldFetchResult.Failure).diagnostic)
        val changes = runCatching { AniWorldScheduleChangeParser().parse(response.html, response.fetchedAt, zoneId, sourceUrl) }
            .getOrElse { return AniWorldSyncResult.Failure("ANIWORLD_CHANGE_PARSE:${it.javaClass.simpleName}") }
        val rows = dao.releaseRowsForSource("ANIWORLD_CALENDAR")
        var applied = 0
        changes.forEach { change ->
            val matchingTitleAnimeIds = rows.asSequence()
                .filter { row ->
                    normalizeAnimeTitle(row.anime.titleGerman.ifBlank {
                        row.anime.titleEnglish ?: row.anime.titleRomaji.orEmpty()
                    }) == change.normalizedTitle
                }
                .map { it.release.animeId }
                .distinct()
                .toList()
            // A shift is title-wide UI information even when no exact episode row exists yet.
            // Associate it only for an unambiguous title match; exact release linking below
            // remains strict about season, episode and language.
            val titleAnimeId = matchingTitleAnimeIds.singleOrNull()
            val languageVariants = when (change.releaseType?.uppercase()) {
                "SUB" -> listOf("GER_SUB")
                "DUB" -> listOf("GER_DUB")
                "SUB+DUB", "DUB+SUB" -> listOf("GER_SUB", "GER_DUB")
                else -> listOf(null)
            }
            languageVariants.forEach { language ->
                val originalDateEpoch = change.previousDate?.atStartOfDay(zoneId)?.toEpochSecond()
                val postponementId = listOf(
                    change.normalizedTitle, change.seasonNumber, change.episodeNumber,
                    language, originalDateEpoch
                ).joinToString(":") { it?.toString() ?: "unknown" }
                val existing = dao.releasePostponement(postponementId)
                val candidates = rows.filter { row ->
                    normalizeAnimeTitle(row.anime.titleGerman.ifBlank { row.anime.titleEnglish ?: row.anime.titleRomaji.orEmpty() }) == change.normalizedTitle &&
                        row.release.seasonNumber == change.seasonNumber &&
                        (change.episodeNumber == null || row.release.episodeNumber == change.episodeNumber) &&
                        (language == null || row.release.releaseLanguage == language) &&
                        (change.previousDate == null ||
                            row.release.expectedAt?.let(Instant::ofEpochSecond)?.atZone(zoneId)?.toLocalDate() == change.previousDate ||
                            existing?.releaseId == row.release.sourceReleaseId)
                }
                val row = existing?.releaseId?.let { id -> rows.firstOrNull { it.release.sourceReleaseId == id } }
                    ?: candidates.singleOrNull()
                val current = row?.release?.expectedAt?.let(Instant::ofEpochSecond)?.atZone(zoneId)
                val siblingTime = rows.asSequence().filter { sibling ->
                    normalizeAnimeTitle(sibling.anime.titleGerman.ifBlank {
                        sibling.anime.titleEnglish ?: sibling.anime.titleRomaji.orEmpty()
                    }) == change.normalizedTitle &&
                        sibling.release.seasonNumber == change.seasonNumber &&
                        (language == null || sibling.release.releaseLanguage == language)
                }.mapNotNull { it.release.expectedAt?.let(Instant::ofEpochSecond)?.atZone(zoneId)?.toLocalTime() }
                    .firstOrNull()
                val localTime = current?.toLocalTime() ?: siblingTime ?: LocalTime.MIDNIGHT
                val previousAt = if (change.relativeDelayMinutes != null && row?.release?.expectedAt != null) {
                    row.release.expectedAt
                } else change.previousDate?.atTime(localTime)?.atZone(zoneId)?.toEpochSecond()
                val revisedAt = when {
                    change.relativeDelayMinutes != null && previousAt != null -> previousAt + change.relativeDelayMinutes * 60L
                    else -> change.revisedDate?.atTime(localTime)?.atZone(zoneId)?.toEpochSecond()
                }
                val changed = existing != null &&
                    (existing.newExpectedAt != revisedAt || existing.reason != change.reason)
                val revision = when {
                    existing == null -> 1
                    changed -> existing.revision + 1
                    else -> existing.revision
                }
                dao.upsertReleasePostponements(listOf(ReleasePostponementEntity(
                    postponementId, row?.release?.sourceReleaseId, row?.release?.animeId ?: titleAnimeId,
                    change.title, change.seasonNumber, change.episodeNumber, language,
                    previousAt, revisedAt, change.reason, change.direction,
                    "ANIWORLD_SCHEDULE_CHANGE", change.sourceUrl, change.evidenceUrl,
                    existing?.detectedAt ?: change.detectedAt.epochSecond,
                    change.detectedAt.epochSecond, true, revision, existing?.notifiedRevision ?: 0
                )))
                if (row != null && !row.release.releaseStatus.startsWith("AVAILABLE")) {
                    if (revisedAt != null) dao.upsertReleaseScheduleHistory(listOf(ReleaseScheduleHistoryEntity(
                        "${row.release.sourceReleaseId}:${change.previousDate}:${change.revisedDate}:${language}",
                        row.release.sourceReleaseId, previousAt, revisedAt, "ANIWORLD_SCHEDULE_CHANGE",
                        change.reason, language, change.detectedAt.epochSecond, change.sourceUrl, change.evidenceUrl
                    )))
                    dao.upsertEpisodeReleases(listOf(row.release.copy(
                        expectedAt = revisedAt ?: row.release.expectedAt,
                        releaseStatus = when {
                            change.direction != "DELAYED" -> "SCHEDULED"
                            revisedAt != null -> "RESCHEDULED"
                            else -> "POSTPONED"
                        }
                    )))
                    applied++
                }
            }
        }
        dao.deleteSupersededUntypedPostponements()
        dao.refreshNextAiring(clock.instant().epochSecond)
        return AniWorldSyncResult.Success(changes.size, applied, applied)
    }
}
