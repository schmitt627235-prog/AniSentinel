package de.anisentinel.app.data.release

import de.anisentinel.app.domain.provider.ProviderEpisodeCheckResult
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AniWorldV2Test {
    private val now = Instant.parse("2026-12-07T15:00:00Z")
    private val zone = ZoneId.of("Europe/Berlin")

    @Test fun calendarImportsGermanTracksAndPreservesSeriesIdentity() {
        val entries = AniWorldCalendarParser().parse(schedule, now, zone)

        assertEquals(setOf("GER_SUB", "GER_DUB"), entries.map { it.releaseLanguage }.toSet())
        assertEquals(2, entries.size)
        val sub = entries.single { it.releaseLanguage == "GER_SUB" }
        assertEquals("psyren", sub.externalId)
        assertEquals(1, sub.seasonNumber)
        assertEquals(7, sub.episodeNumber)
        assertEquals(Instant.parse("2026-12-07T14:40:00Z"), sub.listedAt)
        assertEquals("https://aniworld.to/media/images/channel/desktop/psyren", sub.coverUrl)
    }

    @Test fun fallbackUsesReleaseFlagForExactEpisodeAndTrack() {
        val sub = check("GER_SUB")
        val dub = check("GER_DUB")

        assertTrue(sub.episodeFound)
        assertEquals(true, sub.germanSubAvailable)
        assertNull(sub.availableSince)
        assertFalse(dub.episodeFound)
    }

    @Test fun faqUsesUnprefixedTitlesAndExplicitYears() {
        val source = "https://aniworld.to/faqs/15422-animeverschiebungen-0612-1415"
        val changes = AniWorldScheduleChangeParser().parse(
            """
            <div class="faq-question"><div class="small">
            ----------<br>PSYREN<br>S01 E07<br>
            📅 23.11.2026 ▼ 07.12.2026 (sub)<br>
            📅14.12.2026 ▼ 28.12.2026 (dub)<br>Einschub Special<br>
            ----------<br>Anderer Anime<br>S02 E13 (sub+dub)<br>
            📅 02.01.2026 ▼ 09.12.2026<br>Neujahrspause<br>----------
            </div></div>
            """.trimIndent(),
            now, zone, source
        )

        assertEquals(listOf("PSYREN", "PSYREN", "Anderer Anime"), changes.map { it.title })
        assertEquals(listOf("Sub", "Dub", "Sub+dub"), changes.map { it.releaseType })
        assertEquals(LocalDate.of(2026, 12, 7), changes.first().revisedDate)
        assertEquals(LocalDate.of(2026, 1, 2), changes.last().previousDate)
        assertEquals(source, changes.last().sourceUrl)
    }

    private fun check(language: String) = (AniWorldEpisodePageParser.parseCalendar(
        schedule, AniWorldCalendarParser.CALENDAR_API_URL, "psyren", 1, 7, language, now
    ) as ProviderEpisodeCheckResult.Checked).availability

    private val schedule = """
        {"2026-12-07":[
          {"title":"PSYREN","season":1,"episode":7,"time":"15:40","audio_lang":"ja",
           "subtitle_lang":"de","released":true,"url":"/anime/psyren/staffel-1/episode-7",
           "cover_url":"/media/images/channel/desktop/psyren"},
          {"title":"PSYREN","season":1,"episode":7,"time":"15:40","audio_lang":"ja",
           "subtitle_lang":"en","released":true,"url":"/anime/psyren/staffel-1/episode-7"},
          {"title":"PSYREN","season":1,"episode":7,"time":"15:40","audio_lang":"de",
           "subtitle_lang":null,"released":false,"url":"/anime/psyren/staffel-1"}
        ]}
    """.trimIndent()
}
