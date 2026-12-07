package de.anisentinel.app.data.provider

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class NetflixPublicCatalogParserTest {
    private val url = "https://www.netflix.com/de/title/80156387"
    private val page = run {
        val json = """{"data":{"Show:{\"videoId\":80156387}":{"title":"Little Witch Academia","seasons":{"edges":[{"node":{"__ref":"Season:{\"videoId\":80156388}"}}],"pageInfo":{"hasNextPage":false}}},"Season:{\"videoId\":80156388}":{"title":"Staffel 1","episodes":{"edges":[{"node":{"__ref":"Episode:{\"videoId\":80156389}"}}],"pageInfo":{"hasNextPage":true}}},"Episode:{\"videoId\":80156389}":{"videoId":80156389,"number":1,"title":"Neuanfang"}}}"""
        "<script>netflix.reactContext.models.graphql = JSON.parse('${json.replace("\\", "\\\\")}');</script>"
    }

    @Test fun importsOnlyPublicEpisodeReferencesAndMarksPaginationPartial() {
        val catalog = NetflixPublicCatalogParser.parse(page, url, setOf("Little Witch Academia"))!!
        assertEquals("80156387", catalog.id)
        assertEquals(listOf(NetflixPublicCatalogParser.Episode(1, 1, "80156389", "Neuanfang")), catalog.episodes)
        assertFalse(catalog.complete)
    }

    @Test fun rejectsUnmatchedTitleOrOrigin() {
        assertNull(NetflixPublicCatalogParser.parse(page, url, setOf("Another Anime")))
        assertNull(NetflixPublicCatalogParser.parse(page, "https://other.example/de/title/80156387", setOf("Little Witch Academia")))
    }
}
