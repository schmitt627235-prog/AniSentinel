package de.anisentinel.app.data.provider

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DisneyPlusPublicCatalogParserTest {
    private val url = "https://www.disneyplus.com/de-de/browse/entity-3dd9925f-0eb8-46f4-93d0-30ba887fc8d3"
    private val page = """
        <h1>Jujutsu Kaisen</h1>
        <section><img alt="thumbnail - S3:F1 Die Hinrichtung"></section>
        <section><img alt="thumbnail - S1:F1 Zwiegesicht Sukuna"></section>
        <section hidden><img alt="thumbnail - S2:F1 Der Versteckte Schatz"></section>
        <section><img alt="thumbnail - S3:F1 Die Hinrichtung"></section>
        <img alt="Jujutsu Kaisen 0">
    """.trimIndent()

    @Test fun parsesOnlyDistinctExplicitEpisodeCardsAcrossSeasons() {
        val catalog = DisneyPlusPublicCatalogParser.parse(page, url, setOf("Jujutsu Kaisen"))!!
        assertEquals("3dd9925f-0eb8-46f4-93d0-30ba887fc8d3", catalog.id)
        assertEquals(listOf(3, 1, 2), catalog.episodes.map { it.season })
        assertEquals("Zwiegesicht Sukuna", catalog.episodes[1].title)
    }

    @Test fun rejectsUnmatchedTitleAndUnverifiedOrigin() {
        assertNull(DisneyPlusPublicCatalogParser.parse(page, url, setOf("Another Show")))
        assertNull(DisneyPlusPublicCatalogParser.parse(page, "https://example.org/de-de/browse/entity-3dd9925f-0eb8-46f4-93d0-30ba887fc8d3", setOf("Jujutsu Kaisen")))
    }
}
