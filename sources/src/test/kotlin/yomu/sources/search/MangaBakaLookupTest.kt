package yomu.sources.search

import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import yomu.source.Problem
import yomu.source.SourceException

/** The answers are written by hand after the shape the service had on 2026-12-24. */
class MangaBakaLookupTest {
    private val server = MockWebServer()
    private var now = 0L

    @BeforeTest
    fun start() = server.start()

    @AfterTest
    fun stop() = server.close()

    private fun lookup() = MangaBakaLookup(OkHttpClient(), server.url("/"), nanoTime = { now })

    private fun answer(body: String, code: Int = 200, vararg headers: String) = server.enqueue(
        MockResponse.Builder().code(code).body(body).apply { headers.forEach { addHeader(it) } }.build(),
    )

    private fun find(body: String, words: String = "solo leveling"): List<KnownTitle> {
        answer(body)
        return runBlocking { lookup().find(words) }
    }

    @Test
    fun `reads names and official links`() {
        val hit = find(
            """
            {"status":200,"pagination":{"count":1},"data":[{
              "id":3397,"state":"active","merged_with":null,"type":"manhwa",
              "title":"Solo Leveling","native_title":"나 혼자만 레벨업","romanized_title":"Na Honjaman Level Up",
              "titles":[
                {"language":"ko","traits":["native","official"],"title":"나 혼자만 레벨업","is_primary":true},
                {"language":"ko-Latn","traits":["native"],"title":"Na Honjaman Level Up","is_primary":true},
                {"language":"en","traits":[],"title":"Only I Level Up","is_primary":false},
                {"language":"en","traits":["official"],"title":"Solo Leveling","is_primary":true}
              ],
              "links_v2":[
                {"id":"a","url":"https://namu.wiki/w/x","name":"namu.wiki","name_display":"Namuwiki","type":"info","language":"ko"},
                {"id":"b","url":"https://tapas.io/series/solo-leveling-comic/info","name":"tapas.io","name_display":"Tapas","type":"webplatform","language":"en"},
                {"id":"c","url":"https://yenpress.com/series/solo-leveling-comic","name":"yenpress.com","name_display":"Yen Press","type":"publisher","language":"en"},
                {"id":"d","url":"https://scans.example/solo","name":"tapas.io","name_display":"Tapas","type":"webplatform","language":"en"},
                {"id":"e","url":"https://tapas.io/series/copy","name":"tapas.io","name_display":"Tapas","type":"piracy","language":"en"}
              ]}]}
            """,
        ).single()
        assertEquals("3397", hit.id)
        assertEquals("Solo Leveling", hit.title)
        assertEquals("나 혼자만 레벨업", hit.original)
        assertEquals("Na Honjaman Level Up", hit.romanized)
        assertEquals(listOf("나 혼자만 레벨업", "Na Honjaman Level Up", "Only I Level Up"), hit.otherTitles)
        assertEquals(
            listOf(
                OfficialPlace("Tapas", "https://tapas.io/series/solo-leveling-comic/info", "en"),
                OfficialPlace("Yen Press", "https://yenpress.com/series/solo-leveling-comic", "en"),
            ),
            hit.places,
        )
        assertEquals("https://mangabaka.org/3397", hit.webUrl)
    }

    @Test
    fun `leaves out what it rates pornographic, unless asked for`() {
        val body = """{"data":[{"id":1,"title":"One","content_rating":"pornographic"},{"id":2,"title":"Two","content_rating":"safe"},{"id":3,"title":"Three"}]}"""
        assertEquals(listOf("Two", "Three"), find(body).map { it.title })
        answer(body)
        val all = runBlocking { MangaBakaLookup(OkHttpClient(), server.url("/"), adult = true).find("one") }
        assertEquals(listOf("One", "Two", "Three"), all.map { it.title })
    }

    @Test
    fun `asks for comics only, as typed`() {
        find("""{"data":[]}""", words = " 나 혼자만 & level=up ")
        val asked = server.takeRequest()
        assertEquals("/v1/series/search", asked.url.encodedPath)
        assertEquals("나 혼자만 & level=up", asked.url.queryParameter("q"))
        assertEquals("novel", asked.url.queryParameter("type_not"))
        assertNull(asked.headers["Authorization"])
    }

    @Test
    fun `odd and missing fields cost one entry at most`() {
        val hits = find(
            """
            {"data":[
              null, 7, "x", [], {},
              {"id":1},
              {"id":2,"title":"   "},
              {"id":3,"title":"Merged","state":"merged","merged_with":4},
              {"id":5,"title":"The novel","type":"novel"},
              {"id":"6","title":"Id as text","titles":null,"links_v2":null},
              {"id":7,"title":"Odd lists","titles":[null,{"title":null},{"language":"en"},{"title":"  Kept  "}],
               "links_v2":[null,{},{"url":5,"type":[]},{"url":"https://manta.net/a","type":"webplatform"}]},
              {"id":8,"titles":[{"language":"ko-Latn","title":"Only Latin","traits":null}]},
              {"id":8,"title":"Sent twice"},
              {"id":9,"title":["wrong type"]}
            ]}
            """,
        )
        assertEquals(listOf("6", "7", "8"), hits.map { it.id })
        assertEquals(listOf("Kept"), hits[1].otherTitles)
        assertEquals(listOf(OfficialPlace("Manta", "https://manta.net/a", null)), hits[1].places)
        assertEquals("Only Latin", hits[2].title)
    }

    @Test
    fun `no list and no JSON`() {
        assertEquals(emptyList(), find("""{"status":200}"""))
        val e = assertFailsWith<SourceException> { find("<html>Sign in to the Wi-Fi</html>") }
        assertEquals(Problem.BROKEN, e.problem)
    }

    @Test
    fun `the same words are asked once a day`() = runBlocking {
        val lookup = lookup()
        answer("""{"data":[{"id":1,"title":"One"}]}""")
        lookup.find("one piece")
        now += 3_000_000_000
        assertEquals("One", lookup.find("ONE  Piece!").single().title)
        assertEquals(1, server.requestCount)
        now += 25L * 3600 * 1_000_000_000
        answer("""{"data":[]}""")
        assertEquals(emptyList(), lookup.find("one piece"))
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `after too many requests it stays quiet for as long as it was told`() = runBlocking {
        val lookup = lookup()
        answer("", 429, "Retry-After: 10")
        assertEquals(Problem.BUSY, assertFailsWith<SourceException> { lookup.find("one") }.problem)
        now += 1_000_000_000
        assertEquals(9_000, assertFailsWith<SourceException> { lookup.find("two") }.retryAfterMs)
        assertEquals(1, server.requestCount)
        now += 9_000_000_000
        answer("""{"data":[]}""")
        lookup.find("two")
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `blank words are not sent`() = runBlocking {
        assertTrue(lookup().find("  ").isEmpty())
        assertEquals(0, server.requestCount)
    }

    private fun chart(body: String, kind: TitleKind? = TitleKind.MANHWA, cursor: String? = null, chart: Chart = Chart.POPULAR) = runBlocking {
        answer(body)
        lookup().chart(chart, kind, cursor)
    }

    @Test
    fun `a chart asks for one kind in the order of its popularity, and for nothing adult`() {
        chart("""{"data":[]}""")
        val asked = server.takeRequest().url
        assertEquals("/v1/series/search", asked.encodedPath)
        assertEquals("manhwa", asked.queryParameter("type"))
        assertEquals("popularity_asc", asked.queryParameter("sort_by"))
        assertEquals(listOf("safe", "suggestive"), asked.queryParameterValues("content_rating"))
        assertNull(asked.queryParameter("q"), "nothing that anybody typed")
        chart("""{"data":[]}""", kind = null, cursor = "3", chart = Chart.RISING)
        val next = server.takeRequest().url
        assertEquals(listOf("trending_7d", "3", null), listOf("sort_by", "page", "type").map(next::queryParameter))
    }

    @Test
    fun `a chart brings what a screen needs, in the older shape and in the newer one`() {
        val old = """{"id":1,"type":"manhwa","title":"One","authors":["Ana","Ana"],"description":" What happens. ","genres":["action","slice_of_life"],"status":"releasing",
            "cover":{"raw":{"url":"https://cdn.mangabaka.org/raw.jpg"},"x250":{"x1":"https://cdn.mangabaka.org/250.jpg"},"x350":{"x1":"https://cdn.mangabaka.org/350.jpg","x2":"https://cdn.mangabaka.org/700.jpg"}}}"""
        val new = """{"id":2,"type":"manhwa","title":"Two","authors":[{"name":"Bo"}],"genres":[{"name":"Drama"}],"status":"completed","cover_url_template":"https://cdn.mangabaka.org/plain/w{width}/abc.{format}"}"""
        val (one, two) = chart("""{"data":[$old,$new]}""").items
        assertEquals(TitleKind.MANHWA, one.kind)
        assertEquals(listOf("Ana"), one.authors)
        assertEquals("What happens.", one.description)
        assertEquals(listOf("Action", "Slice of life"), one.genres)
        assertEquals(false to true, one.finished to two.finished)
        assertEquals("https://cdn.mangabaka.org/350.jpg", one.cover?.url)
        assertEquals("https://cdn.mangabaka.org/plain/w360/abc.jpg", two.cover?.url)
        assertEquals(listOf("Bo") to listOf("Drama"), two.authors to two.genres)
    }

    @Test
    fun `a cover from anywhere else isn't shown`() {
        val covers = listOf("https://scans.example/c.jpg", "http://cdn.mangabaka.org/c.jpg", "https://mangabaka.org.example/c.jpg", "nonsense")
        val hits = chart(covers.withIndex().joinToString(",", """{"data":[""", "]}") { (i, url) -> """{"id":$i,"title":"T$i","cover":{"raw":"$url"}}""" }).items
        assertEquals(covers.size, hits.size)
        assertTrue(hits.all { it.cover == null })
    }

    @Test
    fun `should the service not understand the question, the answer is still of the right kind`() {
        val hits = chart("""{"data":[{"id":1,"type":"manga","title":"A"},{"id":2,"type":"manhwa","title":"B"},{"id":3,"type":"manhwa","title":"C","content_rating":"erotica"},{"id":4,"title":"D"}]}""").items
        assertEquals(listOf("B", "D"), hits.map { it.title })
    }

    @Test
    fun `a chart goes on while pages are full, but not for ever`() {
        val full = (1..25).joinToString(",", """{"data":[""", "]}") { """{"id":$it,"title":"T$it"}""" }
        assertEquals("2", chart(full).next)
        assertNull(chart(full, cursor = "20").next)
        assertNull(chart("""{"data":[{"id":1,"title":"Last"}]}""").next)
    }

    @Test
    fun `a chart that was just looked at isn't asked for again`() = runBlocking {
        answer("""{"data":[{"id":1,"title":"A"}]}""")
        val lookup = lookup()
        lookup.chart(Chart.POPULAR, null)
        assertEquals(1, lookup.chart(Chart.POPULAR, null).items.size)
        assertEquals(1, server.requestCount)
    }
}
