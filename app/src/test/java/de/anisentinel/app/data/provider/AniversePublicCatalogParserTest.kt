package de.anisentinel.app.data.provider

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AniversePublicCatalogParserTest {
    private val id = "0GI9SSWIKE985LK2VK3UBEE6WY"
    private val gti = "70a9f6b2-e01c-dfe3-ef0c-dc0ae2d750a5"
    private val url = "https://www.primevideo.com/-/de/detail/$id"
    private val page = """<title>Prime Video: Digimon Adventure - Staffel 1</title>
        <h1><img alt="Digimon Adventure"></h1>
        <script>"benefitId=aniversede","cGTI=amzn1.dv.gti.$gti"</script>
        <div data-automation-id="ep-title-episode-0"><h3>1. So Fing Alles An</h3></div>
        <div data-automation-id="ep-title-episode-1"><h3>2. Greymon</h3></div>"""

    @Test fun requiresTitleOfferAndExactJustWatchGti() {
        val parsed = AniversePublicCatalogParser.parse(page, url, setOf("Digimon Adventure"), gti)!!
        assertEquals(listOf(1, 2), parsed.episodes.map { it.number })
        assertEquals(1, parsed.episodes.first().season)
        assertEquals(2, AniversePublicCatalogParser.parse(page, url, setOf("Digimon"), gti)?.episodes?.size)
        assertNull(AniversePublicCatalogParser.parse(page, url, setOf("Other Title"), null))
        assertNull(AniversePublicCatalogParser.parse(page, url, setOf("Digimon Adventure"), "00000000-0000-0000-0000-000000000000"))
        assertNull(AniversePublicCatalogParser.parse(page.replace("aniversede", "prime"), url, setOf("Digimon Adventure"), gti))
    }

    @Test fun searchCandidatesRequireExactTitle() {
        val html = """<article data-card-title="Digimon Adventure"><a href="/-/de/detail/$id?x=1"></a></article>
            <article data-card-title="Digimon Adventure: 2020"><a href="/-/de/detail/0PGWNGCQHJQA9NH4YRWFE8IDU4"></a></article>"""
        assertEquals(id, AniversePublicCatalogParser.candidates(html, setOf("Digimon Adventure")).first())
        assertEquals(2, AniversePublicCatalogParser.candidates(html, setOf("Digimon")).size)
    }

    @Test fun candidateSearchKeepsLaterMatchingCatalogs() {
        val html = (1..24).joinToString("") { number ->
            "<article data-card-title=\"Digimon $number\"><a href=\"/-/de/detail/${"A".repeat(20)}${number.toString().padStart(2, '0')}\"></a></article>"
        }
        assertEquals(24, AniversePublicCatalogParser.candidates(html, setOf("Digimon")).size)
    }

    @Test fun fallbackCandidatesStillNeedExactOfferAtParseTime() {
        val html = "<article data-card-title=\"Different Listing\"><a href=\"/-/de/detail/$id\"></a></article>"
        assertEquals(listOf(id), AniversePublicCatalogParser.fallbackCandidates(html))
        assertNull(AniversePublicCatalogParser.parse(page, url, setOf("Different Listing"),
            "00000000-0000-0000-0000-000000000000"))
    }
}
