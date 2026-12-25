package io.github.abuctf.yomu

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.github.abuctf.yomu.search.likeIt
import io.github.abuctf.yomu.search.placesFor
import io.github.abuctf.yomu.search.rowsOf
import okhttp3.OkHttpClient
import org.junit.Test
import yomu.sources.shelf.Inside
import yomu.sources.shelf.Shelf

/** What the search tab shows before anybody types, with the list that is really inside the app. */
class DiscoverTest {
    private val offline = OkHttpClient.Builder().addInterceptor(Inside()).addInterceptor { error("asked for ${it.request().url}") }.build()
    private val shelf = Shelf(offline, live = emptyList())

    @Test
    fun `every comic is in one row, and no row is short`() {
        val items = shelf.items.value
        val rows = rowsOf(items)
        assertThat(rows.map { it.first }).containsExactly("Finished, start to end", "Long strips", "Page by page").inOrder()
        for ((name, some) in rows) assertWithMessage(name).that(some.size).isAtLeast(3)
        assertThat(rows.first().second.size).isAtMost(5)
        assertThat(rows.first().second.all { it.series.finished == true }).isTrue()
        assertThat(rows.flatMap { it.second }.map { it.key }).containsExactlyElementsIn(items.map { it.key })
        assertThat(rowsOf(items.take(2))).isEmpty()
    }

    @Test
    fun `next to a title that can't be downloaded are up to three that can`() {
        val items = shelf.items.value
        val titles = shelf.elsewhere.value
        assertThat(titles.size).isAtLeast(100)
        for (title in titles) {
            val like = likeIt(title, items)
            assertWithMessage(title.title).that(like.size).isAtMost(3)
            for (item in like) assertWithMessage(title.title).that(item.genres.intersect(title.genres.toSet())).isNotEmpty()
            if (!title.mature) assertWithMessage(title.title).that(like.none { it.mature }).isTrue()
            assertWithMessage(title.title).that(title.placesFor("en")).isNotEmpty()
        }
    }
}
