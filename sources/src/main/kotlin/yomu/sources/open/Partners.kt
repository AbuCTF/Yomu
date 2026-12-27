package yomu.sources.open

import yomu.sources.catalog.Stand

/** The partner sites, by the ids of their sources, with the names that people know them by. Each has comics of many makers, with permission, and made none of them itself. */
val PARTNERS: Map<String, String> = linkedMapOf("asurascans" to "Asura Scans", "mgeko" to "Mgeko", "thunderscans" to "Thunderscans EN", "comix" to "Comix", "mangafire" to "MangaFire")

/** What the partners' lists say of whether there will be more of a comic, in the few words that all three come down to. */
internal fun stand(words: String?): Stand? = when (words?.trim()?.lowercase()) {
    "ongoing", "releasing", "publishing" -> Stand.GOES_ON
    "completed", "complete", "finished" -> Stand.FINISHED
    "hiatus", "on hold", "on hiatus", "season end" -> Stand.PAUSED
    "axed", "dropped", "cancelled", "canceled", "discontinued" -> Stand.ENDED_EARLY
    else -> null
}
