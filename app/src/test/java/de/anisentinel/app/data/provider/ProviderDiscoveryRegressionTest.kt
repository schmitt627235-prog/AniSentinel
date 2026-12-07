package de.anisentinel.app.data.provider

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import de.anisentinel.app.data.local.AnimeEntity
import de.anisentinel.app.data.local.AniSentinelDatabase
import de.anisentinel.app.data.local.ProviderReferenceEntity
import de.anisentinel.app.data.local.ProviderSeasonMappingEntity
import de.anisentinel.app.data.local.ProviderMetadataIdentityEntity
import de.anisentinel.app.data.local.JustWatchTitleMatchEntity
import de.anisentinel.app.data.anilist.AniListClient
import de.anisentinel.app.data.anilist.CachedAniListRepository
import de.anisentinel.app.data.local.EpisodeReleaseEntity
import de.anisentinel.app.data.release.AniWorldEpisodeFallbackChecker
import de.anisentinel.app.domain.provider.JustWatchPartnerSource
import de.anisentinel.app.domain.provider.JustWatchSourceResult
import de.anisentinel.app.domain.provider.JustWatchTitleMatch
import de.anisentinel.app.domain.provider.MatchConfidence
import de.anisentinel.app.domain.provider.UnconfiguredProviderEpisodeChecker
import de.anisentinel.app.domain.provider.JustWatchCatalogResult
import de.anisentinel.app.domain.provider.JustWatchCatalogSource
import de.anisentinel.app.domain.provider.JustWatchCatalogTitle
import java.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.json.JSONObject

@RunWith(RobolectricTestRunner::class)
class ProviderDiscoveryRegressionTest {
    private lateinit var database: AniSentinelDatabase

    @Before fun setup() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Context>(), AniSentinelDatabase::class.java
        ).allowMainThreadQueries().build()
    }

    @After fun close() = database.close()

    @Test fun homeAndDetailSharePersistedProviderEvidenceEvenWithoutJustWatch() = runBlocking {
        val dao = database.aniSentinelDao()
        dao.upsertAnime(listOf(anime()))
        dao.upsertProviderSeasonMapping(ProviderSeasonMappingEntity(
            "anime", 1, "Crunchyroll", 1, "series", "season", "https://example.org/show",
            "DE", true, 100L
        ))
        dao.upsertProviderMetadataIdentity(ProviderMetadataIdentityEntity(
            "identity", "anime", "ADN", "DE", "123", null, null, null, null, null, 100L
        ))
        val evidence = dao.observeConfirmedProviderEvidence().first()
        assertEquals(listOf("ADN", "Crunchyroll"), ConfirmedProviderTruth.namesForAnime(evidence, "anime"))
        assertEquals(ConfirmedProviderTruth.namesForAnime(evidence, "anime"),
            ConfirmedProviderTruth.byAnime(evidence)["anime"])
        assertEquals("ADN · Crunchyroll",
            CachedAniListRepository(dao, AniListClient()).observeAnime().first().single().provider)
        dao.upsertEpisodeReleases(listOf(EpisodeReleaseEntity(
            "calendar", "anime", 1, null, 1_000L, null,
            "ANIWORLD_CALENDAR", null, null, 100L,
            seasonNumber = 1, releaseLanguage = "GER_SUB"
        )))
        assertEquals("ADN · Crunchyroll",
            CachedAniListRepository(dao, AniListClient())
                .observeActiveAniWorldAnime(0).first().single().provider)
        assertTrue(dao.providerReferences("anime").isEmpty())
    }

    @Test fun failedRefreshKeepsConfirmedHomeAndDetailProviders() = runBlocking {
        val dao = database.aniSentinelDao()
        dao.upsertAnime(listOf(anime()))
        dao.upsertProviderReference(ProviderReferenceEntity(
            "anime", "Netflix", null, "UNOFFICIAL_JUSTWATCH_DIAGNOSTIC", null, 100L, "DE"
        ))
        val before = ConfirmedProviderTruth.namesForAnime(dao.observeConfirmedProviderEvidence().first(), "anime")
        JustWatchCatalogRepository(dao, fakeSource { JustWatchCatalogResult.Failed("OFFLINE", true) })
            .backfillMetadata("anime")
        val after = ConfirmedProviderTruth.namesForAnime(dao.observeConfirmedProviderEvidence().first(), "anime")
        assertEquals(listOf("Netflix"), before)
        assertEquals(before, after)
    }

    @Test fun aniverseChannelKeepsSelectableProviderLabel() {
        assertEquals(listOf("ANIVERSE Amazon Channel"), ConfirmedProviderTruth.namesForAnime(
            listOf(de.anisentinel.app.data.local.ConfirmedProviderEvidenceRow(
                "anime", "ANIVERSE Amazon Channel"
            )), "anime"
        ))
    }

    @Test fun alternativeExactTitlePersistsEveryConfirmedProvider() = runBlocking {
        val dao = database.aniSentinelDao()
        dao.upsertAnime(listOf(anime()))
        val queries = mutableListOf<String>()
        val source = fakeSource { query ->
            queries += query.orEmpty()
            if (query == "Wonder Voyage") JustWatchCatalogResult.Success(titles = listOf(title()))
            else JustWatchCatalogResult.Success()
        }

        val result = JustWatchCatalogRepository(dao, source).backfillMetadata("anime")

        assertTrue(result is JustWatchCatalogResult.Success)
        assertEquals(listOf("Wunderreise", "Wonder Voyage"), queries)
        val references = dao.providerReferences("anime").associateBy { it.provider }
        assertEquals(setOf("Crunchyroll", "ADN", "Apple TV"), references.keys)
        assertEquals("https://www.crunchyroll.com/series/GENERIC", references["Crunchyroll"]?.seriesUrl)
        assertEquals(null, references["ADN"]?.seriesUrl)
    }

    @Test fun justWatchOfferWithoutWebUrlStillConfirmsProvider() = runBlocking {
        val node = JSONObject("""{
          "id":"jw:generic","objectType":"SHOW",
          "content":{"title":"Wonder Voyage","originalReleaseYear":2001},
          "offers":[
            {"package":{"clearName":"Crunchyroll"},"standardWebURL":"https://example.org/show"},
            {"package":{"clearName":"ADN"}}
          ]
        }""")
        val parsed = requireNotNull(UnofficialJustWatchDiagnosticSource().parseCatalogNode(node))
        assertEquals(setOf("Crunchyroll", "ADN"), parsed.providers)
        assertEquals(null, parsed.providerUrls["ADN"])
        val dao = database.aniSentinelDao()
        dao.upsertAnime(listOf(anime()))
        val source = fakeSource { JustWatchCatalogResult.Success(titles = listOf(parsed)) }
        assertTrue(JustWatchCatalogRepository(dao, source).backfillMetadata("anime") is JustWatchCatalogResult.Success)
        assertEquals(setOf("Crunchyroll", "ADN"), dao.providerReferences("anime").map { it.provider }.toSet())
        assertEquals(JustWatchCatalogRepository.FULL_PROVIDER_SOURCE,
            dao.justWatchCatalogTitleForAnime("anime")?.source)
    }

    @Test fun existingIdentityRecoversProvidersMissingFromDirectNodeWithoutChangingTitle() = runBlocking {
        val dao = database.aniSentinelDao()
        dao.upsertAnime(listOf(anime()))
        dao.upsertJustWatchMatches(listOf(JustWatchTitleMatchEntity(
            "match", "anime", "jw:generic", null, "Wonder Voyage", 2026,
            "SHOW", "HIGH", "MATCHED", "TEST", 1L, null
        )))
        val source = object : JustWatchCatalogSource {
            override suspend fun genres() = JustWatchCatalogResult.Success()
            override suspend fun title(justWatchId: String) = JustWatchCatalogResult.Success(
                titles = listOf(title().copy(providers = emptySet(), providerUrls = emptyMap()))
            )
            override suspend fun search(query: String?, genreIds: Set<String>,
                contentTypes: Set<String>, offset: Int, first: Int, sort: String) =
                JustWatchCatalogResult.Success(titles = listOf(
                    title().copy(providers = setOf("Akibapass"), providerUrls = emptyMap()),
                    title().copy(justWatchId = "jw:other", providers = setOf("Netflix"))
                ))
        }

        val result = JustWatchCatalogRepository(dao, source).backfillMetadata("anime")

        assertTrue(result is JustWatchCatalogResult.Success)
        assertEquals(listOf("Akibapass"), dao.providerReferences("anime").map { it.provider })
        assertEquals(listOf("AKIBA PASS"), ConfirmedProviderTruth.namesForAnime(
            dao.observeConfirmedProviderEvidence().first(), "anime"
        ))
    }

    @Test fun exactMovieTitleCanConfirmProviderWithoutAssumingItIsASeries() = runBlocking {
        val dao = database.aniSentinelDao()
        dao.upsertAnime(listOf(anime()))
        val source = fakeSource { query ->
            if (query == "Wonder Voyage") JustWatchCatalogResult.Success(titles = listOf(
                title().copy(contentType = "MOVIE", providers = setOf("Netflix"), providerUrls = emptyMap())
            )) else JustWatchCatalogResult.Success()
        }

        assertTrue(JustWatchCatalogRepository(dao, source).backfillMetadata("anime") is JustWatchCatalogResult.Success)
        assertEquals(listOf("Netflix"), dao.providerReferences("anime").map { it.provider })
    }

    @Test fun localizedLabelsForSameJustWatchIdShareConfirmedOfferEvidence() {
        val german = title().copy(title = "Wunderreise", providers = emptySet(), providerUrls = emptyMap())
        val english = title().copy(title = "Wonder Voyage", providers = setOf("Netflix"),
            providerUrls = mapOf("Netflix" to "https://www.netflix.com/title/123"))
        val merged = UnofficialJustWatchDiagnosticSource()
            .mergeCatalogOfferEvidence(listOf(german, english))

        assertEquals(setOf("Netflix"), merged[0].providers)
        assertEquals(setOf("Netflix"), merged[1].providers)
        assertEquals("https://www.netflix.com/title/123", merged[0].providerUrls["Netflix"])
        assertEquals("Wunderreise", merged[0].title)
        assertEquals("Wonder Voyage", merged[1].title)
    }

    @Test fun networkFailureDoesNotRemoveConfirmedReference() = runBlocking {
        val dao = database.aniSentinelDao()
        dao.upsertAnime(listOf(anime()))
        dao.upsertProviderReference(ProviderReferenceEntity(
            "anime", "Crunchyroll", "https://www.crunchyroll.com/series/GENERIC",
            "CRUNCHYROLL_ANONYMOUS_CATALOG", null, 1L, "DE"
        ))
        val source = fakeSource { JustWatchCatalogResult.Failed("NETWORK", true) }

        JustWatchCatalogRepository(dao, source).backfillMetadata("anime")

        assertEquals(1, dao.providerReferences("anime").size)
    }

    @Test fun backgroundLookupUsesSafeAlternativeTitleAndKeepsMultipleProviders() = runBlocking {
        val dao = database.aniSentinelDao()
        val now = Instant.parse("2026-09-27T12:00:00Z")
        dao.upsertAnime(listOf(anime()))
        dao.upsertEpisodeReleases(listOf(EpisodeReleaseEntity(
            "scheduled", "anime", 1, null, now.plusSeconds(3_600).epochSecond,
            null, "ANIWORLD_CALENDAR", null, null, now.epochSecond,
            seasonNumber = 1, releaseLanguage = "GER_SUB"
        )))
        val queries = mutableListOf<String>()
        val source = object : JustWatchPartnerSource {
            override suspend fun lookup(
                title: String, year: Int?, contentType: String,
                seasonNumber: Int?, episodeNumber: Int
            ): JustWatchSourceResult {
                queries += title
                return if (title == "Wonder Voyage") JustWatchSourceResult.Success(
                    listOf(JustWatchTitleMatch(
                        "jw:generic", null, "Wonder Voyage", null, 2026, "SHOW", MatchConfidence.HIGH
                    )), emptyList(), catalogTitles = listOf(this@ProviderDiscoveryRegressionTest.title())
                ) else JustWatchSourceResult.Success(emptyList(), emptyList())
            }
        }
        val repository = ProviderPipelineRepository(
            dao, source, UnconfiguredProviderEpisodeChecker,
            AniWorldEpisodeFallbackChecker(loader = { error("unused") })
        )

        repository.syncTitleProviders(now, setOf("anime"))

        assertEquals(listOf("Wunderreise", "Wonder Voyage"), queries)
        assertEquals(setOf("Crunchyroll", "ADN", "Apple TV"),
            dao.providerReferences("anime").map { it.provider }.toSet())
    }

    @Test fun shortParentAliasAndSimilarSpinOffAreRejected() {
        val aliases = JustWatchAliasPolicy.safeAliases(
            anime().copy(titleGerman = "Wonder Voyage: Side Story", titleEnglish = "Wonder Voyage")
        )
        assertFalse("Wonder Voyage" in aliases)
        assertEquals(null, JustWatchMetadataMatchPolicy.uniqueCandidate(
            aliases, 2026, "SHOW", listOf(title().copy(title = "Wonder Voyage"))
        ))
    }

    @Test fun unrelatedSingletonLookupIsNotAcceptedAsProviderIdentity() {
        val result = JustWatchTitleMatcher.decideExact(
            listOf("Wonder Voyage"), 2026, "SHOW",
            listOf(JustWatchTitleMatch(
                "jw:spin-off", null, "Wonder Voyage: Side Story", null,
                2026, "SHOW", MatchConfidence.HIGH
            ))
        )
        assertTrue(result is TitleMatchDecision.NoMatch)
    }

    private fun anime() = AnimeEntity(
        "anime", null, null, "Wunderreise", "Wonder Voyage", null, null,
        "", null, null, null, 2026, null, 1L
    )

    private fun title() = JustWatchCatalogTitle(
        "jw:generic", "Wonder Voyage", 2026, "SHOW", emptySet(), null, null,
        setOf("Crunchyroll", "ADN", "Apple TV"),
        mapOf("Crunchyroll" to "https://www.crunchyroll.com/series/GENERIC",
            "Apple TV" to "https://tv.apple.com/de/show/generic/umc.cmc.generic"),
        null, null, Instant.EPOCH
    )

    private fun fakeSource(searchResult: (String?) -> JustWatchCatalogResult) =
        object : JustWatchCatalogSource {
            override suspend fun genres() = JustWatchCatalogResult.SourceNotConfigured
            override suspend fun search(
                query: String?, genreIds: Set<String>, contentTypes: Set<String>,
                offset: Int, first: Int, sort: String
            ) = searchResult(query)
        }
}
