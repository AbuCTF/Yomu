package io.github.abuctf.yomu

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.github.abuctf.yomu.data.Aim
import io.github.abuctf.yomu.data.Chapter
import io.github.abuctf.yomu.data.ChapterRow
import io.github.abuctf.yomu.data.Kind
import io.github.abuctf.yomu.data.Origin
import io.github.abuctf.yomu.data.Series
import io.github.abuctf.yomu.data.SeriesRow
import io.github.abuctf.yomu.look.ComicLight
import io.github.abuctf.yomu.search.AtHome
import io.github.abuctf.yomu.search.Hit
import io.github.abuctf.yomu.search.Part
import io.github.abuctf.yomu.search.Way
import io.github.abuctf.yomu.search.beginning
import io.github.abuctf.yomu.search.dayWords
import io.github.abuctf.yomu.search.firstOf
import io.github.abuctf.yomu.search.hasScene
import io.github.abuctf.yomu.search.isStrip
import io.github.abuctf.yomu.search.title
import io.github.abuctf.yomu.look.inParts
import io.github.abuctf.yomu.search.likeIt
import io.github.abuctf.yomu.search.placesFor
import io.github.abuctf.yomu.search.partnerRowsOf
import io.github.abuctf.yomu.search.rowsOf
import io.github.abuctf.yomu.search.settle
import io.github.abuctf.yomu.search.toReadOn
import io.github.abuctf.yomu.search.usualName
import io.github.abuctf.yomu.search.whyNot
import java.io.IOException
import java.net.ConnectException
import java.time.Instant
import java.time.ZoneOffset
import javax.net.ssl.SSLHandshakeException
import okhttp3.OkHttpClient
import org.junit.Test
import yomu.engine.Net
import yomu.source.Permission
import yomu.source.Problem
import yomu.source.SeriesCard
import yomu.source.SeriesKey
import yomu.source.SourceException
import yomu.sources.ServerKind
import yomu.sources.SignIn
import yomu.sources.net.OtherKind
import yomu.sources.search.Found
import yomu.sources.search.Place
import yomu.sources.search.SearchState
import yomu.sources.shelf.Inside
import yomu.sources.shelf.Shelf

/** What Discover, the search and the servers decide, with the list that is really inside the app. */
class DiscoverTest {
    private val offline = OkHttpClient.Builder().addInterceptor(Inside()).addInterceptor { error("asked for ${it.request().url}") }.build()
    private val shelf = Shelf(offline, live = emptyList())
    private val items = shelf.items.value
    private val titles = shelf.elsewhere.value

    @Test
    fun `at the top are the five that were picked, and the next one with a picture for one that has gone`() {
        val first = listOf("peppercarrot", "bound-by-law", "minifantasytheater", "order-of-tales", "3rd-voice")
        assertThat(firstOf(items).map { it.id }).isEqualTo(first)
        val fewer = firstOf(items.filter { it.id != "bound-by-law" })
        assertThat(fewer.take(4).map { it.id }).isEqualTo(first - "bound-by-law")
        assertThat(fewer).hasSize(5)
        assertThat(fewer.last().scene).isNotNull()
        assertThat(fewer.last().mayCrop).isTrue()
    }

    @Test
    fun `every comic is in one row, and no row is short`() {
        val rows = rowsOf(items)
        assertThat(rows.map { it.first }).containsExactly("Finished, start to end", "Long strips", "Page by page").inOrder()
        for ((name, some) in rows) assertWithMessage(name).that(some.size).isAtLeast(3)
        assertThat(rows.first().second.size).isAtMost(5)
        assertThat(rows.first().second.all { it.series.finished == true }).isTrue()
        assertThat(rows.flatMap { it.second }.map { it.key }).containsExactlyElementsIn(items.map { it.key })
        assertThat(rowsOf(items.take(2))).isEmpty()
    }

    @Test
    fun `the partner comics have a row for each partner site`() {
        val partner = items.filter { it.series.rights.permission == Permission.CREATOR_SAYS_YES }
        val rows = partnerRowsOf(partner)
        assertThat(rows.map { it.first }).containsExactly("From Asura Scans", "From Mgeko", "From Thunderscans EN", "From Comix", "From MangaFire").inOrder()
        assertThat(rows.flatMap { it.second }.map { it.key }).containsExactlyElementsIn(partner.map { it.key })
        for ((name, some) in rows) assertWithMessage(name).that(some.size).isAtLeast(3)
    }

    @Test
    fun `no row begins with a comic that isn't for children`() {
        for ((name, some) in rowsOf(items)) assertWithMessage(name).that(some.first().mature).isFalse()
        assertThat(firstOf(items).first().mature).isFalse()
    }

    @Test
    fun `next to a title that can't be downloaded are up to three that can`() {
        assertThat(titles.size).isAtLeast(100)
        for (title in titles) {
            val like = likeIt(title, items)
            assertWithMessage(title.title).that(like.size).isAtMost(3)
            for (item in like) assertWithMessage(title.title).that(item.genres.intersect(title.genres.toSet())).isNotEmpty()
            if (!title.mature) assertWithMessage(title.title).that(like.none { it.mature }).isTrue()
            assertWithMessage(title.title).that(title.placesFor("en")).isNotEmpty()
        }
    }

    @Test
    fun `a long word goes on in a new line only where one of its parts begins`() {
        assertThat("MiniFantasyTheater".inParts().split('\u200B')).containsExactly("Mini", "Fantasy", "Theater").inOrder()
        assertThat("The McCoys".inParts()).isEqualTo("The McCoys")
    }

    private fun row(id: Long, title: String) = SeriesRow(Series(id, title.lowercase(), title, addedAt = 0), 10, 0, 4, 0, 0, 0)

    @Test
    fun `a comic with new chapters is only among those, and none of them is missed`() {
        fun one(id: Long, fresh: Int = 0, freshAt: Long = 0, read: Int = 0, openedAt: Long = 0) = row(id, "Comic $id").let { it.copy(series = it.series.copy(openedAt = openedAt), read = read, fresh = fresh, freshAt = freshAt) }
        fun next(comic: Long, part: Double? = null) = comic to ChapterRow(Chapter(id = comic + 100, seriesId = comic, key = "1", position = 1, fileName = "1.cbz", kind = Kind.DOWNLOAD, place = "$comic", addedAt = 0), null, null, part, null, null)
        val new = List(10) { one(it + 1L, fresh = 1, freshAt = 500L + it, read = 3, openedAt = 100L + it) }
        val begun = List(10) { one(it + 11L, read = 3, openedAt = 100L + it) }
        // The first two were never opened, one of them has nothing new, and the last one was read to its end.
        val others = listOf(one(21, fresh = 2, freshAt = 900), one(22), one(23, openedAt = 300), one(24, fresh = 1, freshAt = 950, read = 9))
        val nexts = mapOf(next(21), next(22), next(23, part = 0.4)) + (new + begun).map { next(it.series.id) }
        val (first, second) = toReadOn(new + begun + others, nexts)
        assertThat(first.map { it.row.series.id }).isEqualTo(listOf(21L) + (10L downTo 1L))
        assertThat(second.map { it.row.series.id }).isEqualTo(listOf(23L) + (20L downTo 14L))
        fun List<SeriesRow>.still() = map { if (it.series.id in setOf(21L, 23L, 20L, 9L)) it.copy(aim = Aim.PAUSED) else it }
        val (going, on) = toReadOn((new + begun + others).still(), nexts)
        assertWithMessage("nobody goes on with one that stands still").that((going + on).map { it.row.series.id }).isEqualTo((10L downTo 1L) - 9L + (19L downTo 12L))
        assertThat(toReadOn(emptyList(), emptyMap())).isEqualTo(emptyList<Any>() to emptyList<Any>())
    }

    private fun served(vararg names: String) = names.map { name -> Found(name, name, emptyList(), listOf(Place("Home server", SeriesCard(SeriesKey("home", name), name, chapterCount = 5)))) }
    private fun said(words: String, vararg found: String) = SearchState(words, served(*found), emptyList(), emptyList(), emptyList(), null, true)
    private fun List<Hit>.names() = map { hit ->
        when (hit) {
            is Hit.Own -> hit.row.series.title
            is Hit.Free -> hit.item.series.card.title
            is Hit.Served -> hit.found.title
            is Hit.Official -> hit.title.title
        }
    }

    @Test
    fun `your own comics are found from the first letter, and all that Yomu knows from the second`() {
        val phone = AtHome(listOf(row(1, "Paper Tigers"), row(2, "Salt Tower")), emptyList(), items, titles)
        assertThat(phone.answers("p", null).hits.names()).containsExactly("Paper Tigers")
        assertThat(phone.answers("pe", null).hits.names()).contains("Pepper&Carrot")
        assertThat(phone.answers("towr", null).run { hits.names().take(2) to isGuess }).isEqualTo(listOf("Salt Tower", "Tower of God") to true)
        assertThat(phone.answers("tower", null).isGuess).isFalse()
        // Whatever fits as it is makes a guess unnecessary.
        assertThat(phone.answers("tigers", null).hits.names()).containsExactly("Paper Tigers")
    }

    @Test
    fun `search finds both Solo Leveling titles`() {
        val phone = AtHome(emptyList(), emptyList(), items, titles)
        assertThat(phone.answers("solo leveling", null).hits.names()).containsAtLeast("Solo Leveling", "Solo Leveling: Ragnarok")
    }

    @Test
    fun `a comic in the library is found by its other names, and by who made it`() {
        val pepper = items.first { it.id == "peppercarrot" }
        val god = titles.first { it.title == "Tower of God" }
        val other = listOfNotNull(god.original, god.romanized).plus(god.otherTitles).first { it != god.title }
        val phone = AtHome(listOf(row(1, "My witch"), row(2, "Tower of God")), listOf(Origin(1, pepper.key.source, pepper.key.series, "Somewhere")), items, titles)
        for (words in listOf("My witch", "Pepper", "Revoy")) assertWithMessage(words).that(phone.answers(words, null).hits.names()).contains("My witch")
        // Somebody's own files have no other names. Those of a well-known title do.
        assertThat((phone.answers(other, null).hits.first() as Hit.Own).row.series.title).isEqualTo("Tower of God")
    }

    @Test
    fun `a comic is there once, wherever it was found, and keeps its place when it comes into the library`() {
        val gaia = items.first { it.id == "gaia" }
        val before = AtHome(emptyList(), emptyList(), items, titles).answers("gaia", said("gaia", "Gaia of the Sea")).hits
        assertThat(before.names()).containsExactly("Gaia", "Gaia of the Sea").inOrder()
        val origin = Origin(7, gaia.key.source, gaia.key.series, "Somewhere")
        val after = AtHome(listOf(row(7, "Gaia")), listOf(origin), items, titles).answers("gaia", said("gaia", "Gaia of the Sea")).hits
        assertThat(after.first()).isInstanceOf(Hit.Own::class.java)
        assertThat(after.map { it.id }).isEqualTo(before.map { it.id })
    }

    @Test
    fun `what a server found under another name counts, but not for words that were typed since`() {
        // Without Yomu's own list, which has titles that are close to nearly everything.
        val phone = AtHome(emptyList(), emptyList(), emptyList(), emptyList())
        assertThat(phone.answers("jeonja", said("jeonja", "The Wanderer")).hits.names()).containsExactly("The Wanderer")
        assertThat(phone.answers("jeonjae", said("jeonja", "The Wanderer")).hits).isEmpty()
    }

    @Test
    fun `nothing moves in a list that somebody looks at`() {
        fun next(shown: String, new: String, frozen: Boolean = true) = settle(shown.toList(), new.toList(), frozen) { it }.let { (rows, waiting) -> rows.joinToString("") to waiting }
        assertThat(next("bd", "abcd", frozen = false)).isEqualTo("abcd" to 0)
        assertThat(next("", "abcd")).isEqualTo("abcd" to 0)
        assertThat(next("bd", "abcde")).isEqualTo("bde" to 2)
        // Something that isn't found anymore stays as well, and nothing is lost.
        assertThat(next("bd", "bxy")).isEqualTo("bdxy" to 0)
        assertThat(next("bd", "xy")).isEqualTo("bd" to 2)
    }

    @Test
    fun `a server without a name is called what it is at home, and by its address elsewhere`() {
        assertThat(usualName("192.168.1.20:25600", emptyList())).isEqualTo("Home server")
        assertThat(usualName("http://nas.local", listOf("Home server"))).isEqualTo("Home server 2")
        assertThat(usualName("https://comics.example.com/komga", listOf("Home server"))).isEqualTo("comics.example.com")
    }

    @Test
    fun `an error stands at the field that it belongs to, and says what helps`() {
        val (wifi, mobile) = Net(online = true) to Net(online = true, metered = true, wifi = false)
        fun why(e: Exception, address: String = "192.168.1.20:25600", net: Net = wifi, kind: ServerKind = ServerKind.KOMGA, way: SignIn = SignIn.API_KEY, hasName: Boolean = false) = whyNot(e, kind, way, address, hasName, net)
        val signIn = SourceException(Problem.SIGN_IN, "no")
        assertThat(why(signIn).run { at to text }).isEqualTo(Part.KEY to "Komga didn’t accept this key. Copy it again from your account settings there.")
        assertThat(why(signIn, way = SignIn.PASSWORD, hasName = true).at).isEqualTo(Part.PASSWORD)
        assertThat(why(signIn, kind = ServerKind.OPDS, way = SignIn.PASSWORD).at).isEqualTo(Part.USER)
        assertThat(why(OtherKind("no")).text).isEqualTo("Something answers there, but it isn’t Komga. Is it Kavita or OPDS?")
        assertThat(why(ConnectException()).run { at to text }).isEqualTo(Part.ADDRESS to "Nothing answers at 192.168.1.20:25600. Is the server on, and is the number after the colon right?")
        assertThat(why(ConnectException(), net = mobile).text).isEqualTo("192.168.1.20 is a home address, and this phone is on mobile data. Connect to that Wi-Fi first.")
        assertThat(why(ConnectException(), "comics.example.com", mobile).text).isEqualTo("Nothing answers at comics.example.com. Is the server on?")
        // Without encryption the key could be read by everybody in between, and at home there is nobody in between.
        assertThat(why(SSLHandshakeException("no"), "https://192.168.1.20").way).isEqualTo(Way.HTTP)
        assertThat(why(SSLHandshakeException("no"), "https://comics.example.com").way).isNull()
        assertThat(why(IOException(), "http://").at).isEqualTo(Part.ADDRESS)
    }

    @Test
    fun `the partner comic is in the list with its credit, its scene and as a strip`() {
        val item = items.first { it.id == "thunderscans-chaebol" }
        assertThat(item.title).isEqualTo("The Chaebol Family’s Genius Monster")
        assertThat(item.series.rights.permission).isEqualTo(Permission.CREATOR_SAYS_YES)
        assertThat(item.series.rights.credit).contains("Thunderscans")
        assertThat(item.series.authors).containsExactly("Nakdong Duck")
        assertThat(item.isStrip).isTrue()
        assertThat(item.mature).isFalse()
        assertThat(item.hasScene).isTrue()
        assertThat(item.cover).isNotNull()
        assertThat(item.light).isNotNull()
        assertThat(item.series.webUrl).isEqualTo("https://en-thunderscans.com/comics/the-chaebol-familys-genius-monster/")
    }

    @Test
    fun `the famous Thunderscans comics are in the list, each with its own pictures and credit`() {
        val partner = items.filter { it.key.source == "thunderscans" }
        assertThat(partner.map { it.title }).containsAtLeast(
            "The Chaebol Family’s Genius Monster", "Demonic Emperor", "Tales of Demons and Gods", "Shangri-La Frontier",
            "Return of the Devourer", "The Eternal Supreme", "All Hail the Sect Leader",
        )
        for (item in partner) {
            assertWithMessage(item.title).that(item.series.rights.credit).contains("Thunderscans")
            assertWithMessage(item.title).that(item.cover).isNotNull()
            assertWithMessage(item.title).that(item.light).isNotNull()
            assertWithMessage(item.title).that(item.series.authors).doesNotContain("Thunderscans EN")
            assertWithMessage(item.title).that(item.genres).isNotEmpty()
        }
        assertThat(partner.count { it.isStrip }).isAtLeast(10)
        assertThat(partner.count { !it.isStrip }).isAtLeast(3)
        assertThat(partner.map { it.series.publisher }).contains("Thunderscans EN")
    }

    @Test
    fun `the partner comics from Mgeko and Asura Scans are in the list with their credits`() {
        val partner = items.filter { it.series.rights.permission == Permission.CREATOR_SAYS_YES && it.key.source != "thunderscans" }
        assertThat(partner.map { it.series.publisher }).containsAtLeast("Mgeko", "Asura Scans")
        assertThat(partner.size).isAtLeast(20)
        assertThat(partner.map { it.title }).contains("Solo Leveling")
        val overgeared = partner.first { it.id == "asura-overgeared" }
        assertThat(overgeared.series.authors).containsExactly("LEE Dong Wook", "PARK Saenal").inOrder()
        assertThat(overgeared.series.artist).isEqualTo("REDICE Studio")
        assertThat(overgeared.series.publisher).isEqualTo("Asura Scans")
        assertThat(overgeared.series.status).isEqualTo("Ongoing")
        assertThat(overgeared.genres).contains("Action")
        assertThat(overgeared.series.rights.credit).contains("Asura Scans")
        val mgeko = partner.first { it.id == "mgeko-genius-actor" }
        assertThat(mgeko.series.publisher).isEqualTo("Mgeko")
        // Mgeko doesn't say who made it, and hasn't made it itself.
        assertThat(mgeko.series.authors).isEmpty()
        assertThat(mgeko.series.rights.credit).contains("Mgeko")
        for (item in partner) {
            assertWithMessage(item.title).that(item.cover).isNotNull()
            assertWithMessage(item.title).that(item.light).isNotNull()
            assertWithMessage(item.title).that(item.genres).isNotEmpty()
            assertWithMessage(item.title).that(item.series.authors).containsNoneOf("Mgeko", "Asura Scans")
        }
    }

    @Test
    fun `a partner site that an older Yomu wrote down as the author isn't shown as one`() {
        fun makers(source: String, name: String, authors: String) = Origin(1, source, "a", name, authors).makers
        assertThat(makers("mgeko", "Mgeko", "Mgeko")).isEmpty()
        assertThat(makers("thunderscans", "Thunderscans EN", "Thunderscans EN")).isEmpty()
        assertThat(makers("asurascans", "Asura Scans", "Taesun")).isEqualTo("Taesun")
        // Some free comics are by the very people whose site they are on.
        assertThat(makers("positivenegatives", "PositiveNegatives", "PositiveNegatives")).isEqualTo("PositiveNegatives")
    }

    @Test
    fun `an old list says from when it is`() {
        fun at(text: String) = Instant.parse(text).toEpochMilli()
        fun words(then: String) = dayWords(at(then), at("2026-12-25T09:00:00Z"), ZoneOffset.UTC) { "8:10 AM" }
        assertThat(words("2026-12-25T08:10:00Z")).isEqualTo("8:10 AM")
        assertThat(words("2026-12-24T23:50:00Z")).isEqualTo("yesterday")
        assertThat(words("2026-12-22T10:00:00Z")).isEqualTo("Tuesday")
        assertThat(words("2026-12-18T10:00:00Z")).contains("2026")
    }

    @Test
    fun `a download that has to wait says for what`() {
        val (all, noInternet, nothing) = Triple(Net(online = true), Net(online = false), Net(online = false, wifi = false))
        fun words(net: Net, waits: Boolean = false, isLocal: Boolean = false, isInside: Boolean = false) = beginning(net, waits, isLocal, isInside).trim()
        assertThat(words(all)).isEqualTo("Downloading")
        assertThat(words(nothing)).isEqualTo("Waiting for internet with")
        assertThat(words(Net(online = true, metered = true, wifi = false), waits = true)).isEqualTo("Waiting for Wi-Fi with")
        // A server at home needs no internet, and what came with the app needs nothing at all.
        assertThat(words(noInternet, isLocal = true)).isEqualTo("Downloading")
        assertThat(words(nothing, isLocal = true)).isEqualTo("Waiting for Wi-Fi with")
        // Through a tunnel it can be reached, and that costs the same as any other.
        val tunnel = Net(online = true, metered = true, wifi = false, tunnel = true)
        assertThat(words(tunnel, waits = true, isLocal = true)).isEqualTo("Waiting for Wi-Fi with")
        assertThat(words(tunnel, isLocal = true)).isEqualTo("Downloading")
        assertThat(words(nothing, isInside = true)).isEqualTo("Downloading")
    }
}
