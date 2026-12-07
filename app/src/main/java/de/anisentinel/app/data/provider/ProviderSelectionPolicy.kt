package de.anisentinel.app.data.provider

import de.anisentinel.app.data.local.ProviderPreferenceEntity
import de.anisentinel.app.data.local.ProviderReferenceEntity
import de.anisentinel.app.data.local.ProviderSeasonMappingEntity

object ProviderSelectionPolicy {
    data class Result(val references: List<ProviderReferenceEntity>, val reason: String)

    fun select(
        seasonNumber: Int,
        references: List<ProviderReferenceEntity>,
        mappings: List<ProviderSeasonMappingEntity>,
        preferences: List<ProviderPreferenceEntity>
    ): Result {
        if (references.isEmpty()) return Result(emptyList(), "NO_PROVIDER_REFERENCE")
        val availableProviders = mappings.filter {
            it.canonicalSeasonNumber == seasonNumber && it.region == "DE" && it.available
        }.map { normalize(it.provider) }.toSet()
        fun reference(provider: String) = references.firstOrNull { it.provider.equals(provider, true) }
            ?: references.firstOrNull {
                normalize(it.provider) == normalize(provider) &&
                    !(provider.equals("Crunchyroll", true) && it.provider.contains("Amazon", true))
            }
            ?: references.firstOrNull { normalize(it.provider) == normalize(provider) }

        preferences.firstOrNull {
            it.seasonNumber == seasonNumber && normalize(it.provider) in availableProviders
        }?.let { preference -> reference(preference.provider)?.let { return Result(listOf(it), "USER_SEASON") } }
        // An anime-wide choice may come from a confirmed German JustWatch provider
        // reference before its complete provider catalogue has finished importing.
        preferences.firstOrNull { it.seasonNumber == 0 }
            ?.let { preference -> reference(preference.provider)?.let { return Result(listOf(it), "USER_ANIME") } }
        references.firstOrNull {
            normalize(it.provider) == "crunchyroll" && normalize(it.provider) in availableProviders
        }?.let { return Result(listOf(it), "AUTO_CRUNCHYROLL") }
        references.firstOrNull { normalize(it.provider) in availableProviders }
            ?.let { return Result(listOf(it), "AUTO_CONFIRMED_DACH") }

        // A stale or unrelated mapping cannot suppress a confirmed provider's
        // individual episode probe. It is only positive evidence for that provider.
        return Result(
            references.sortedBy { if (normalize(it.provider) == "crunchyroll") 0 else 1 },
            if (mappings.any { it.canonicalSeasonNumber == seasonNumber }) "REDISCOVERY" else "DISCOVERY"
        )
    }

    private fun normalize(value: String) = value.lowercase()
        .replace(" amazon channel", "")
        .replace(Regex("[^a-z0-9]+"), "")
        .replace("standardwithads", "")
        .replace("withads", "")
}
