package yomu.sources.catalog

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.jupiter.api.Assumptions.assumeTrue
import yomu.sources.open.AsuraScansSource
import yomu.sources.open.MgekoSource
import yomu.sources.open.ThunderscansSource

/**
 * Reads the first pages of the partners' real lists. Skipped unless asked for:
 * `YOMU_MGEKO=1 YOMU_ASURA=1 YOMU_THUNDERSCANS=1 ./gradlew :sources:test --tests "*ListsLiveTest*"`.
 */
class ListsLiveTest {
    private fun look(name: String, make: (OkHttpClient) -> Listed) = runBlocking {
        assumeTrue(System.getenv(name) != null, "$name is not set")
        val site = make(OkHttpClient())
        val first = site.listed()
        val second = site.listed(assertNotNull(first.next))
        val all = first.entries + second.entries
        assertTrue(all.size >= 20, "only ${all.size} comics on two pages")
        // One that gets a chapter in this very moment can be on both.
        assertTrue(all.distinctBy { it.key }.size >= all.size - 2)
        assertTrue(assertNotNull(first.pages) > 2)
        assertTrue(all.all { it.title.isNotBlank() })
        for (what in listOf<Pair<String, (Entry) -> Any?>>("cover" to { it.cover }, "chapters" to { it.chapters })) {
            val some = all.count { what.second(it) != null }
            assertTrue(some >= all.size * 0.9, "only $some of ${all.size} have ${what.first}")
        }
        assertNotNull(site.cover(all.first { it.cover != null }.cover!!).url)
        // What the list leaves out has to come from somewhere else.
        val apart = site.genresApart
        if (apart.isEmpty()) {
            assertTrue(all.count { it.genres.isNotEmpty() } >= all.size * 0.8)
            assertTrue(all.count { it.newest != null } >= all.size * 0.8)
        } else {
            assertTrue(site.ofGenre(apart.first { it.words == "Action" }.id).items.isNotEmpty())
            assertTrue(site.lately().isNotEmpty())
        }
        assertEquals(setOf(site.id), all.mapTo(HashSet()) { it.key.source })
    }

    @Test fun `the list of Mgeko is as Yomu knows it`() = look("YOMU_MGEKO", ::MgekoSource)
    @Test fun `the list of Asura Scans is as Yomu knows it`() = look("YOMU_ASURA", ::AsuraScansSource)
    @Test fun `the list of Thunderscans EN is as Yomu knows it`() = look("YOMU_THUNDERSCANS") { ThunderscansSource(it) }
}
