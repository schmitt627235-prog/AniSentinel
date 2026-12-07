package de.anisentinel.app.ui

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderCatalogImportPolicyTest {
    @Test fun failedPassDoesNotKillImportWorker() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val firstEntered = CompletableDeferred<Unit>()
            val secondCompleted = CompletableDeferred<Unit>()
            val passes = AtomicInteger()
            val coordinator = ProviderCatalogImportCoordinator(scope, Dispatchers.Default) {
                if (passes.incrementAndGet() == 1) {
                    firstEntered.complete(Unit)
                    throw IllegalStateException("transient")
                }
                secondCompleted.complete(Unit)
            }
            coordinator.request()
            withTimeout(5_000) { firstEntered.await() }
            coordinator.request()
            withTimeout(5_000) { secondCompleted.await() }
            assertEquals(2, passes.get())
        } finally { scope.cancel() }
    }

    @Test fun confirmedProviderDoesNotPretendUnsupportedCatalogIsLoaded() {
        assertEquals(ProviderCatalogStatus.PROVIDER_EPISODE_PROBE_READY,
            ProviderCatalogStatusPolicy.resolve("Netflix", listOf("Netflix"), emptyList(),
                emptyList(), null, emptySet()))
        assertEquals(ProviderCatalogStatus.PROVIDER_CATALOG_LOADING,
            ProviderCatalogStatusPolicy.resolve("Crunchyroll", listOf("Crunchyroll"), emptyList(),
                emptyList(), "Crunchyroll", emptySet()))
        assertEquals(ProviderCatalogStatus.PROVIDER_CATALOG_FAILED,
            ProviderCatalogStatusPolicy.resolve("Crunchyroll", listOf("Crunchyroll"), emptyList(),
                emptyList(), null, setOf("Crunchyroll")))
    }

    @Test fun cachedCatalogEpisodeRemainsAvailableWithoutMappingDuringOfflineRefresh() {
        val release = de.anisentinel.app.data.local.EpisodeReleaseEntity(
            "provider:episode", "anime", 1, null, null, "Crunchyroll",
            "CRUNCHYROLL_CATALOG", "https://example.org/episode", "https://example.org/episode",
            100L, seasonNumber = 1, isHistoricalImport = true
        )
        assertEquals(ProviderCatalogStatus.PROVIDER_CATALOG_AVAILABLE,
            ProviderCatalogStatusPolicy.resolve("Crunchyroll", listOf("Crunchyroll"), emptyList(),
                listOf(release), null, setOf("Crunchyroll")))
    }

    @Test fun signalDuringRunningImportTriggersAnotherPass() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val entered = CompletableDeferred<Unit>()
            val releaseFirst = CompletableDeferred<Unit>()
            val secondCompleted = CompletableDeferred<Unit>()
            val passes = AtomicInteger()
            val coordinator = ProviderCatalogImportCoordinator(scope, Dispatchers.Default) {
                when (passes.incrementAndGet()) {
                    1 -> { entered.complete(Unit); releaseFirst.await() }
                    2 -> secondCompleted.complete(Unit)
                }
            }
            coordinator.request()
            withTimeout(5_000) { entered.await() }
            coordinator.request()
            releaseFirst.complete(Unit)
            withTimeout(5_000) { secondCompleted.await() }
            assertEquals(2, passes.get())
        } finally { scope.cancel() }
    }

    @Test fun failedImportIsRetriedAfterBoundedDelayAndNotLost() {
        val anime = "retry-example"
        ProviderCatalogImportPolicy.clear(anime)
        assertTrue(ProviderCatalogImportPolicy.canAttempt(anime, "Crunchyroll", 1_000L))
        ProviderCatalogImportPolicy.record(anime, "Crunchyroll", 1_000L, false)
        assertFalse(ProviderCatalogImportPolicy.canAttempt(anime, "Crunchyroll", 2_000L))
        assertTrue(ProviderCatalogImportPolicy.canAttempt(anime, "ADN", 2_000L))
        assertTrue(ProviderCatalogImportPolicy.canAttempt(anime, "Crunchyroll", 2_800L))
        ProviderCatalogImportPolicy.clear(anime)
    }

    @Test fun existingCatalogIsReusedOnlyWhenItHasEpisodesAndRecentConfirmation() {
        assertTrue(ProviderCatalogImportPolicy.hasFreshCatalog(1_000L, true, 2_000L))
        assertFalse(ProviderCatalogImportPolicy.hasFreshCatalog(1_000L, false, 2_000L))
        assertFalse(ProviderCatalogImportPolicy.hasFreshCatalog(1_000L, true, 30_000L))
    }
}
