package io.github.abuctf.yomu

import android.content.Context
import io.github.abuctf.yomu.downloads.Hardware
import io.github.abuctf.yomu.downloads.Vault
import io.github.abuctf.yomu.search.PartnerLists
import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockResponseBody
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import okhttp3.OkHttpClient
import okio.Buffer
import okio.BufferedSink
import yomu.engine.Clock
import yomu.engine.Disk
import yomu.engine.FileDisk
import yomu.engine.HttpFetcher
import yomu.engine.Net
import yomu.engine.Rules
import yomu.source.Chapter
import yomu.source.ChapterKey
import yomu.source.ChapterList
import yomu.source.ChapterSource
import yomu.source.Limits
import yomu.source.PageRef
import yomu.source.Paged
import yomu.source.Permission
import yomu.source.Problem
import yomu.source.Rights
import yomu.source.Series
import yomu.source.SeriesCard
import yomu.source.SeriesKey
import yomu.source.SourceException
import yomu.sources.catalog.Entry
import yomu.sources.catalog.Kind
import yomu.sources.catalog.ListPage
import yomu.sources.catalog.Listed
import yomu.sources.catalog.Stand
import yomu.sources.open.AsuraScansSource
import yomu.sources.open.MgekoSource
import yomu.sources.open.PepperCarrotSource
import yomu.sources.open.ThunderscansSource
import yomu.sources.release.Releases
import yomu.sources.search.KnownTitle
import yomu.sources.search.TitleLookup
import yomu.sources.shelf.Inside
import yomu.sources.shelf.Shelf

/** A comic server on this computer. Its pages come over a real connection, and a test can spoil that connection. */
class TestSource(override val id: String = "open-shelf", override val name: String = "Open Shelf", private val local: Boolean = false) : ChapterSource, Closeable {
    class Item(val id: String, val number: String?, val title: String, val pages: List<ByteArray>)

    val series = ConcurrentHashMap<String, List<Item>>()
    val finished = HashSet<String>()
    val otherTitles = HashMap<String, List<String>>()
    val authors = HashMap<String, List<String>>()

    /** What else it says about a comic, such as who drew it. */
    val about = ConcurrentHashMap<String, Series.() -> Series>()

    /** The comics that somebody wanted to know more about, each time. */
    val described = CopyOnWriteArrayList<String>()

    /** When a chapter came, by its id, where the source says that. */
    val published = ConcurrentHashMap<String, Instant>()

    /** Pages that come with an error, or only the first half of them, by "chapter/number". */
    val refused = ConcurrentHashMap<String, Int>()
    val cut: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Pages of which only so many bytes come, by "chapter/number", and then nothing for as long as they stand here. The connection stays open. */
    val halted = ConcurrentHashMap<String, Int>()

    private inner class Halting(private val path: String, private val bytes: ByteArray) : MockResponseBody {
        override val contentLength = bytes.size.toLong()
        override fun writeTo(sink: BufferedSink) {
            var sent = 0
            while (sent < bytes.size) {
                val now = minOf(halted[path] ?: bytes.size, bytes.size)
                if (now > sent) {
                    sink.write(bytes, sent, now - sent)
                    sink.flush()
                    sent = now
                } else Thread.sleep(10)
            }
        }
    }

    /** Other bytes than the page had, as when a server hands out a damaged file. */
    val swapped = ConcurrentHashMap<String, ByteArray>()

    /** How many pages its list says a chapter has, if that isn't true. */
    val promised = ConcurrentHashMap<String, Int>()

    /** The chapters whose pages have names and sizes in its list, as on a server with somebody's files. */
    val named: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** The chapters that it hands out to nobody. */
    val locked: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** The chapters whose pages somebody wanted to know, each time. */
    val lookedUp = CopyOnWriteArrayList<String>()

    /** Nothing more is sent after so many pages, until a test raises it. */
    @Volatile var most = Int.MAX_VALUE
        set(value) {
            field = value
            only = null
        }

    /** Nothing but these pages is sent, by "chapter/number". */
    @Volatile private var only: Set<String>? = null

    /** Lets the first [pages] of one chapter through, and holds the rest back. Which chapter gets its turn after a lot of silence is up to the downloader. */
    fun letThrough(title: String, chapter: Int, pages: Int) = letThrough(title, chapter, (1..pages).toList())

    fun letThrough(title: String, chapter: Int, pages: List<Int>) {
        most = Int.MAX_VALUE
        only = series.getValue(title)[chapter - 1].let { item -> pages.mapTo(HashSet()) { "${item.id}/$it" } }
    }

    /** So many pages of one chapter come, whichever are asked for first. The connection for any other one stays open, and nothing comes. */
    private class Held(val chapter: String, private val pages: Int) {
        private val through = HashSet<String>()

        @Synchronized fun lets(path: String): Boolean = path in through || through.size < pages && through.add(path)
    }

    @Volatile private var held: Held? = null

    /** Holds a chapter up after [pages] of it, for as long as a test needs that. How fast this computer is doesn't matter then. */
    fun hold(title: String, chapter: Int, pages: Int) {
        held = Held(series.getValue(title)[chapter - 1].id, pages)
    }

    fun letGo() {
        held = null
    }

    /** Bytes in a second, for each connection. 0 is as fast as it goes. */
    @Volatile var speed = 0L

    /** Its license, if somebody asks for the text. */
    @Volatile var licenseUrl: String? = null

    /** What the source says instead of an answer. */
    @Volatile var trouble: Exception? = null

    /** Until this is done, the source hasn't answered yet. */
    @Volatile var answer: CompletableDeferred<Unit>? = null

    /** Every page that was asked for, in that order. */
    val asked = CopyOnWriteArrayList<String>()
    private val server = MockWebServer()

    override val limits get() = Limits(Double.POSITIVE_INFINITY, atOnce = 2, local = local)

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.url.pathSegments.drop(1).joinToString("/")
                val (chapter, page) = request.url.pathSegments.takeLast(2)
                val bytes = swapped[path] ?: (if (chapter == "cover") java.io.File("src/test/covers/$page.jpg").takeIf { it.exists() }?.readBytes() ?: series[page]?.first()?.pages?.first() else null)
                    ?: series.values.flatten().firstOrNull { it.id == chapter }?.pages?.getOrNull(page.toInt() - 1) ?: return MockResponse(404)
                // Two can ask at the same time, and each has to know how many there were before it.
                val count = synchronized(asked) {
                    if (chapter != "cover") asked += path
                    asked.size
                }
                while (held?.let { it.chapter == chapter && !it.lets(path) } == true) Thread.sleep(10)
                refused[path]?.let { return MockResponse(it) }
                if (count > most || only?.contains(path) == false && chapter != "cover") return MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build()
                return MockResponse.Builder().addHeader("Content-Type", "image/jpeg").apply { if (halted.containsKey(path)) body(Halting(path, bytes)) else body(Buffer().write(bytes)) }
                    .apply { if (speed > 0) throttleBody(speed / 20, 50, TimeUnit.MILLISECONDS) }
                    .apply { if (path in cut) onResponseBody(SocketEffect.CloseSocket()) }.build()
            }
        }
        server.start()
    }

    fun put(title: String, vararg chapters: Pair<String, List<ByteArray>>) {
        series[title] = chapters.map { (name, pages) -> Item("$title $name".replace(' ', '-').lowercase(), name.substringBefore(". ").takeIf { it.toDoubleOrNull() != null }, name.substringAfter(". "), pages) }
    }

    fun cover(title: String) = PageRef(server.url("/covers/cover/$title").toString())
    private fun card(title: String) = SeriesCard(SeriesKey(id, title), title, otherTitles[title].orEmpty(), cover(title), series[title]?.size)

    override suspend fun series(key: SeriesKey): Series {
        described += key.series
        answer?.await()
        trouble?.let { throw it }
        if (key.series !in series.keys) throw SourceException(Problem.GONE, "No longer on the server")
        return Series(card(key.series), Rights(Permission.OPEN_LICENSE, licenseUrl = licenseUrl, credit = "${key.series} by ${authors[key.series]?.joinToString(" and ") ?: "Hana Seo"}, CC BY 4.0"), authors[key.series] ?: listOf("Hana Seo"), finished = key.series in finished)
            .let { about[key.series]?.invoke(it) ?: it }
    }

    override suspend fun chapters(key: SeriesKey, marker: String?): ChapterList? {
        trouble?.let { throw it }
        val items = series[key.series].orEmpty()
        fun count(item: Item) = promised[item.id] ?: item.pages.size
        val now = items.joinToString { "${it.id} ${count(it)}" }
        return if (now == marker) null else ChapterList(items.map { Chapter(key.chapter(it.id), it.title, it.number, pageCount = count(it), bytes = it.pages.sumOf { page -> page.size.toLong() }, published = published[it.id]) }, now)
    }

    /** The titles on each page of its list, and what leads to the next. */
    var list: ((String?) -> Pair<List<String>, String?>)? = null

    override suspend fun browse(cursor: String?) = list?.invoke(cursor)?.let { (titles, next) -> Paged(titles.map(::card), next) } ?: Paged(series.keys.sorted().map(::card))

    override suspend fun search(query: String, cursor: String?): Paged<SeriesCard> {
        trouble?.let { throw it }
        return Paged(series.keys.sorted().filter { title -> (otherTitles[title].orEmpty() + title).any { it.contains(query, ignoreCase = true) } }.map(::card))
    }

    override suspend fun pages(chapter: ChapterKey): List<PageRef> {
        trouble?.let { throw it }
        lookedUp += chapter.chapter
        if (chapter.chapter in locked) throw SourceException(Problem.NOT_ALLOWED, "Only for members")
        val item = series[chapter.series]?.firstOrNull { it.id == chapter.chapter } ?: throw SourceException(Problem.GONE, "No longer on the server")
        return item.pages.mapIndexed { i, page ->
            val url = server.url("/pages/${item.id}/${i + 1}").toString()
            if (item.id in named) PageRef(url, name = "${i + 1}.jpg", bytes = page.size.toLong()) else PageRef(url)
        }
    }

    override fun pageOf(chapter: ChapterKey): String? = "https://comics.example/read/${chapter.chapter}"

    override fun close() {
        letGo()
        halted.clear()
        server.close()
    }
}

/** A partner whose whole list goes on the phone, [size] comics at a time. What can be read of them is on [shelf]. */
class TestPartner(private val shelf: TestSource, private val size: Int = 10) : ChapterSource by shelf, Listed {
    override val id get() = shelf.id
    override val name get() = shelf.name

    /** The one with the newest chapter first. */
    val list = CopyOnWriteArrayList<Entry>()

    /** Each page of the list that somebody asked for. */
    val asked = CopyOnWriteArrayList<Int>()

    /** What its site says instead of a page of the list. */
    @Volatile var silence: Exception? = null

    /** Adds one that came after all others. */
    fun list(title: String, vararg genres: String, chapters: Int = 12, days: Long = 1, stand: Stand? = Stand.GOES_ON, kind: Kind? = Kind.MANHWA, rating: Float? = null, mature: Boolean = false) {
        list += Entry(SeriesKey(id, title), title, cover = title, chapters = chapters, newest = Instant.now() - Duration.ofDays(days), stand = stand, kind = kind, genres = genres.toSet(), mature = mature, rating = rating)
    }

    /** What its site finds, as soon as it answers. Otherwise that is what it has. */
    @Volatile var finds: (suspend (String) -> List<SeriesCard>)? = null

    override suspend fun search(query: String, cursor: String?) = finds?.let { Paged(it(query)) } ?: shelf.search(query, cursor)

    override suspend fun listed(cursor: String?): ListPage {
        val page = cursor?.toInt() ?: 1
        asked += page
        silence?.let { throw it }
        val pages = (list.size + size - 1) / size
        return ListPage(list.drop((page - 1) * size).take(size), if (page < pages) "${page + 1}" else null, pages)
    }

    override fun cover(address: String) = shelf.cover(address)
}

/** The same picture as a file of its own. A server that sends one file for many pages looks to the downloader as if it had only an error picture left. */
fun ByteArray.named(name: String): ByteArray = if (this[0] == 'R'.code.toByte()) {
    // A WebP file ends with parts that have a name and a length, and nobody reads one that nobody knows.
    val note = name.toByteArray().let { if (it.size % 2 == 1) it + 0 else it }
    fun number(n: Int) = byteArrayOf(n.toByte(), (n shr 8).toByte(), (n shr 16).toByte(), (n shr 24).toByte())
    copyOf(4) + number(size + 8 + note.size - 8) + copyOfRange(8, size) + "NAME".toByteArray() + number(note.size) + note
} else copyOf(2) + byteArrayOf(-1, -2, 0, (name.length + 2).toByte()) + name.toByteArray() + copyOfRange(2, size)

/** Seals nothing. The real one needs a chip that only phones have. */
class TestVault : Vault {
    var isLost = false
    override fun seal(text: String) = text.reversed()
    override fun open(sealed: String) = if (isLost) null else sealed.reversed()
}

/** A phone's connection, disk and clock, with nothing in it that has to be waited for longer than a test wants to. */
class TestHardware(val folder: File, var http: OkHttpClient = OkHttpClient()) {
    val net = MutableStateFlow(Net(online = true))

    /** How long until a page that its source has lost is asked for once more, and then given up. Only counts before the first download. */
    var second = 3_600_000L

    /** How long a chapter rests after a page that its source held back again and again. Only counts before the first download. */
    var pause = 300L

    /** So much stays free, and the downloads wait below that. Only counts before the first download. */
    var spare = 0L

    /** So much time has gone by that no test has waited for. */
    @Volatile var later = 0L

    /** What is free on the phone. Not what is free on the computer, or no two pictures would be the same. */
    @Volatile var room = 38_000_000_000L
    val hardware by lazy { Hardware(
        net,
        object : Clock {
            override fun running() = System.nanoTime() / 1_000_000 + later
            override fun wall() = System.currentTimeMillis()
        },
        object : Disk by FileDisk(folder.toPath()) {
            override fun free() = room
        }, folder, 1, HttpFetcher(http),
        Rules(firstWait = 50, longestWait = 200, pauseFirst = pause, pauseLongest = maxOf(1000, pause), busyFirst = 100, beat = 200, look = 300, spareDisk = spare, asideFirst = second),
    ) }
}

/** Knows only what a test tells it. The real one is on the internet, where no test goes. */
class TestLookup : TitleLookup {
    override val name = "MangaBaka"
    override val credit = "Titles and links from MangaBaka"
    val titles = CopyOnWriteArrayList<KnownTitle>()
    val asked = CopyOnWriteArrayList<String>()

    override suspend fun find(words: String): List<KnownTitle> {
        asked += words
        return titles.filter { title -> (title.otherTitles + title.title).any { it.contains(words, ignoreCase = true) } }
    }
}

/** @param free what is inside the app: the list of free comics, and their covers. Never the real list, because that leads to the internet. */
fun testGraph(context: Context, db: io.github.abuctf.yomu.data.Db, scope: CoroutineScope, phone: TestHardware, vararg sources: ChapterSource, lookup: TitleLookup = TestLookup(), releases: ((OkHttpClient) -> Releases)? = null, free: (String) -> InputStream? = { null }): Graph {
    val inside = Inside(free)
    phone.http = phone.http.newBuilder().addInterceptor(inside).build()
    return Graph(context, db, scope, graphicsMemory = false, hardware = { phone.hardware }, vault = TestVault(), inside = inside, shelf = { Shelf(it, live = sources.toList(), inside = inside, addresses = emptyList()) }, lookup = { lookup }, releases = releases, pauses = QUICK)
}

/** No test waits as long between two pages of a list as a site would like it. */
private val QUICK = PartnerLists.Pauses(usual = 10, watched = 10, idle = 200, failed = 100, refused = 200, longest = 400)

/** The comics as they really are, but only what is inside the app. Whatever isn't gets no answer. */
fun insideGraph(context: Context, db: io.github.abuctf.yomu.data.Db, scope: CoroutineScope, phone: TestHardware): Graph {
    val inside = Inside()
    fun OkHttpClient.alone() = newBuilder().addInterceptor(inside).addInterceptor { throw java.io.IOException("No test goes to the internet") }.build()
    phone.http = phone.http.alone()
    return Graph(context, db, scope, graphicsMemory = false, hardware = { phone.hardware }, vault = TestVault(), inside = inside, shelf = { http ->
        val alone = http.alone()
        Shelf(alone, live = listOf(PepperCarrotSource(alone, inside = inside, folder = File(phone.folder, "lists")), ThunderscansSource(alone), MgekoSource(alone), AsuraScansSource(alone)), inside = inside, addresses = emptyList())
    }, lookup = { TestLookup() })
}

/** A list of free comics as the app has it inside, for series of [source]. The covers are the drawn ones. */
class TestShelf(source: ChapterSource, vararg comics: Comic) : (String) -> InputStream? {
    class Comic(val title: String, val genres: List<String>, val chapters: Int, val license: String = "CC BY 4.0", val mature: Boolean = false, val isStrip: Boolean = false, val moods: List<String> = emptyList(), val hasScene: Boolean = false, val about: String = "A courier carries one letter through a city that forgot the way to the sea. Nobody has told her who wrote it.")

    private val list = buildJsonObject {
        put("format", 1)
        put("made", "2026-12-24T18:00:00Z")
        putJsonArray("series") {
            for (comic in comics) addJsonObject {
                put("id", comic.title.lowercase().replace(' ', '-'))
                put("title", comic.title)
                put("place", source.id)
                put("at", comic.title)
                putJsonArray("authors") { add("Hana Seo") }
                put("line", "One letter, and nobody who wrote it.")
                put("about", comic.about)
                putJsonArray("genres") { comic.genres.forEach { add(it) } }
                put("finished", true)
                if (comic.isStrip) put("layout", "strip")
                putJsonArray("moods") { comic.moods.forEach { add(it) } }
                put("permission", "license")
                put("license", comic.license)
                put("licenseUrl", "https://creativecommons.org/licenses/${comic.license.removePrefix("CC ").lowercase().replace(' ', '/')}/")
                put("credit", "${comic.title} by Hana Seo, ${comic.license}")
                put("statedAt", "https://example.org/about")
                put("web", "https://example.org/")
                put("chapters", comic.chapters)
                put("bytes", comic.chapters * 6_000_000L)
                put("mature", comic.mature)
                if (File("src/test/covers/${comic.title}.jpg").exists()) for (picture in listOfNotNull("cover", "scene".takeIf { comic.hasScene })) putJsonObject(picture) {
                    put("file", "covers/${comic.title}.jpg")
                }
            }
        }
        putJsonArray("elsewhere") {
            for ((title, kind, address) in listOf(Triple("Tower of God", "manhwa", "https://www.webtoons.com/en/fantasy/tower-of-god/list?title_no=95"), Triple("One Piece", "manga", "https://www.viz.com/one-piece"))) addJsonObject {
                put("title", title)
                put("kind", kind)
                put("line", "A line about it, in Yomu's own words.")
                putJsonArray("places") { addJsonObject { put("url", address) } }
            }
        }
    }.toString()

    override fun invoke(path: String): InputStream? = if (path == "list.json") list.byteInputStream() else File("src/test", path).takeIf { path.startsWith("covers/") && it.exists() }?.inputStream()
}

/** A Komga server at home with one series of three chapters. Its list begins with a page of nothing but a series that was thrown away. */
class TestKomga(private val pages: List<ByteArray>) : Closeable {
    @Volatile var key = "first-key"
    private val server = MockWebServer()
    val address: String get() = "http://${server.hostName}:${server.port}"

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.headers["X-API-Key"] != key) return MockResponse(401)
                val path = request.url.pathSegments
                return when {
                    path.last() == "me" -> json("""{"roles":["FILE_DOWNLOAD","PAGE_STREAMING"]}""")
                    path.takeLast(2) == listOf("series", "list") -> when {
                        "fullTextSearch" in request.body?.utf8().orEmpty() -> json("""{"content":[$SERIES],"last":true}""")
                        request.url.queryParameter("page") == "0" -> json("""{"content":[{"id":"S0","name":"Old","deleted":true}],"last":false}""")
                        else -> json("""{"content":[$SERIES],"last":true}""")
                    }
                    path.takeLast(2) == listOf("books", "list") -> json("""{"content":[${(1..3).joinToString { book(it) }}],"last":true,"totalElements":3}""")
                    path.takeLast(2) == listOf("series", "S1") -> json(SERIES)
                    path.last() == "pages" -> json(pages.mapIndexed { i, page -> """{"number":${i + 1},"fileName":"${i + 1}.jpg","sizeBytes":${page.size}}""" }.joinToString(prefix = "[", postfix = "]"))
                    path.getOrNull(path.size - 2) == "pages" -> MockResponse.Builder().addHeader("Content-Type", "image/jpeg").body(Buffer().write(pages[path.last().toInt() - 1])).build()
                    path.getOrNull(path.size - 2) == "books" -> json(book(path.last().drop(1).toInt()))
                    else -> MockResponse(404)
                }
            }
        }
        server.start()
    }

    private fun json(text: String) = MockResponse.Builder().addHeader("Content-Type", "application/json").body(text).build()
    private fun book(number: Int) = """{"id":"B$number","name":"$number","media":{"status":"READY","mediaProfile":"DIVINA","pagesCount":${pages.size}},"metadata":{"title":"Night $number","number":"$number"}}"""

    override fun close() = server.close()

    private companion object {
        const val SERIES = """{"id":"S1","name":"The Night Porter","booksCount":3,"metadata":{"title":"The Night Porter"}}"""
    }
}

/**
 * The list that is really inside the app, but every chapter comes from [source], so nothing asks the internet. The pictures of comics
 * that aren't inside the app come from the folder in `YOMU_PICTURES`, for whoever wants to see the screens with them.
 */
class RealShelf(private val source: ChapterSource) : (String) -> InputStream? {
    private val inside = "/yomu/shelf"
    private val pictures = System.getenv("YOMU_PICTURES")?.let(::File)
    private val json = Json.parseToJsonElement(RealShelf::class.java.getResourceAsStream("$inside/list.json")!!.reader().readText()).jsonObject
    private val list = JsonObject(
        json + ("series" to JsonArray(json.getValue("series").jsonArray.map { it.jsonObject }.map { one -> JsonObject(one + ("place" to JsonPrimitive(source.id)) + ("at" to one.getValue("title"))) })),
    ).toString()

    /** Gives [test] as many chapters of each as the list says, or [others] if it doesn't. */
    fun fill(test: TestSource, others: Int = 39, chapters: (Int) -> List<Pair<String, List<ByteArray>>>) {
        for (one in json.getValue("series").jsonArray) test.authors[one.jsonObject.getValue("title").jsonPrimitive.content] = one.jsonObject.getValue("authors").jsonArray.map { it.jsonPrimitive.content }
        for (one in json.getValue("series").jsonArray) {
            val id = one.jsonObject.getValue("id").jsonPrimitive.content
            val count = one.jsonObject["chapters"]?.jsonPrimitive?.int ?: others
            // The partner titles beyond the one in the title-card test only need a few chapters in a stand-in server.
            val shown = if ((id.startsWith("thunderscans-") && id != "thunderscans-chaebol") || id.startsWith("mgeko-") || id.startsWith("asura-") || id.startsWith("comix-") || id.startsWith("mangafire-")) minOf(count, 3) else count
            test.put(one.jsonObject.getValue("title").jsonPrimitive.content, *chapters(shown).toTypedArray())
        }
    }

    override fun invoke(path: String): InputStream? = when {
        path == "list.json" -> list.byteInputStream()
        !path.startsWith("covers/") -> null
        else -> RealShelf::class.java.getResourceAsStream("$inside/$path") ?: pictures?.resolve(path)?.takeIf { it.isFile }?.inputStream()
    }
}
