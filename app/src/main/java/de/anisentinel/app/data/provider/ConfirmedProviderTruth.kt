package de.anisentinel.app.data.provider

import de.anisentinel.app.data.local.ConfirmedProviderEvidenceRow
import de.anisentinel.app.domain.provider.ProviderVisibilityPolicy

/** Shared interpretation of persisted German provider evidence for home and detail screens. */
object ConfirmedProviderTruth {
    fun byAnime(rows: List<ConfirmedProviderEvidenceRow>): Map<String, List<String>> =
        rows.groupBy { it.animeId }.mapValues { (_, evidence) -> names(evidence) }

    fun namesForAnime(rows: List<ConfirmedProviderEvidenceRow>, animeId: String): List<String> =
        names(rows.filter { it.animeId == animeId })

    private fun names(rows: List<ConfirmedProviderEvidenceRow>): List<String> =
        rows.asSequence()
            .mapNotNull { row -> ProviderVisibilityPolicy.canonicalId(row.provider)?.let { it to row.provider } }
            .groupBy({ it.first }, { it.second })
            .map { (id, sources) ->
                if (id == "aniverse" && sources.any { it.contains("amazon", true) })
                    "ANIVERSE Amazon Channel"
                else ProviderVisibilityPolicy.displayName(id)
            }
            .sortedWith(String.CASE_INSENSITIVE_ORDER)
            .toList()
}
