package yomu.engine

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import yomu.source.ArchiveRef
import yomu.source.ArchiveSource
import yomu.source.ChapterKey
import yomu.source.Limits
import yomu.source.PageRef
import yomu.source.PageSource
import yomu.source.Problem
import yomu.source.SourceException
import kotlin.random.Random

const val SECOND = 1000L
const val MINUTE = 60 * SECOND
const val HOUR = 60 * MINUTE
const val DAY = 24 * HOUR

class FakePage(val name: String?, var bytes: ByteArray, val listed: PageRef.() -> PageRef = { this })

/** A source with chapters that can be changed at any time. An address says which chapter and page it is for, and when it was handed out. */
open class FakeSource(override val id: String, private val rig: Rig, override val limits: Limits = Limits(100.0, 2)) : PageSource {
    val chapters = HashMap<String, MutableList<FakePage>>()
    var asked = ArrayList<Pair<Long, String>>()
    var before: suspend (chapter: String) -> List<PageRef>? = { null }
    /** Chapters that came inside the app. They may have other pages than the ones at the source. */
    val inside = HashMap<String, List<FakePage>>()
    override fun isInside(chapter: ChapterKey) = chapter.chapter in inside
    /** Puts a chapter of the source into the app as well, as it is or [anew] as smaller pictures with other names. */
    fun ship(name: String, anew: Boolean = false) { inside[name] = chapters.getValue(name).mapIndexed { i, p -> if (anew) FakePage("in-$name-$i", Pictures.png("inside/$id/$name/$i".hashCode(), 400)) else p } }

    fun chapter(name: String, pages: Int, size: Int = 1000, named: Boolean = true): Label {
        chapters[name] = MutableList(pages) { FakePage(if (named) "$name-p$it" else null, Pictures.png("$id/$name/$it".hashCode(), size)) }
        return label(name)
    }
    fun label(name: String) = Label(ChapterKey(id, "series", name), "Series", "Chapter $name")

    override suspend fun pages(chapter: ChapterKey): List<PageRef> {
        inside[chapter.chapter]?.let { return it.mapIndexed { i, p -> p.listed(PageRef("inside|$id|${chapter.chapter}|$i", p.name)) } }
        asked += rig.now to chapter.chapter
        before(chapter.chapter)?.let { return it }
        delay(50)
        return chapters[chapter.chapter].orEmpty().mapIndexed { i, p -> p.listed(PageRef("$id|${chapter.chapter}|$i|${rig.now}", p.name)) }
    }
}

/** A source that hands out each chapter as one ZIP file. */
class FakeShelf(id: String, private val rig: Rig, limits: Limits = Limits(100.0, 2)) : FakeSource(id, rig, limits), ArchiveSource {
    /** What the server does with a request for a piece. */
    var ranges = true
    var mark: () -> String? = { "v1" }
    private val zips = HashMap<List<ByteArray>, ByteArray>()

    override suspend fun archive(chapter: ChapterKey): ArchiveRef? {
        if (isInside(chapter)) return null
        asked += rig.now to chapter.chapter
        before(chapter.chapter); delay(50)
        if (asPages) return null
        return if (chapter.chapter in chapters) ArchiveRef("$id|${chapter.chapter}|0|${rig.now}") else throw SourceException(Problem.GONE, "no such chapter")
    }
    /** It has changed its mind and hands out single pages now. */
    var asPages = false
    override suspend fun pages(chapter: ChapterKey): List<PageRef> = if (asPages || isInside(chapter)) super.pages(chapter) else throw SourceException(Problem.NOT_ALLOWED, "only to read online")
    /** Puts the file together in another order each time, with the same length. */
    var anew = false; private var turn = false
    /** Something else than a comic, which the server sends for the chapter [only], or for each of them. [sent] counts the bytes. */
    var file: ByteArray? = null; var only: String? = null; var sent = 0L
    fun zip(chapter: String): ByteArray = file?.takeIf { only == null || only == chapter } ?: (if (anew) HashMap() else zips).getOrPut(chapters.getValue(chapter).map { it.bytes }) {
        turn = !turn; ByteArrayOutputStream().also { out -> ZipOutputStream(out).use { z -> z.setLevel(0); chapters.getValue(chapter).withIndex().let { if (anew && turn) it.reversed() else it.toList() }.forEach { (i, p) -> z.putNextEntry(ZipEntry("page $i.png").apply { time = 0 }); z.write(p.bytes); z.closeEntry() } } }.toByteArray()
    }
}

/** Stands in for openComic of the sources module, which has tests of its own. */
class TestArchive(bytes: ByteArray) : Archive {
    private val found = ArrayList<Pair<String, ByteArray?>>()
    init {
        val z = ZipInputStream(ByteArrayInputStream(bytes))
        while (true) { val e = try { z.nextEntry } catch (_: IOException) { found += "?" to null; null } ?: break; val page = try { z.readBytes() } catch (_: IOException) { null }; found += e.name to page; if (page == null) break }
        check(found.isNotEmpty()) { "not a ZIP file" }
    }
    override val pages get() = found.map { it.first }
    override fun read(index: Int) = found[index].second
    override fun close() {}
}

/** Everything around the engine: a clock that can jump, a line with a speed, a disk that can lose power. Hours pass in milliseconds. */
class Rig(val test: TestScope, val world: World = World(), val rules: Rules = Rules(), var boot: Int = 1, val off: Store.Off = Store.Off(), val disk: Disk = world.disk, val ledger: Ledger = world.ledger) {
    var asleep = 0L
    var clockError = 0L
    val now get() = test.currentTime + asleep
    val net = MutableStateFlow(Net(true)); val settings = MutableStateFlow(Settings())
    val sources = HashMap<String, FakeSource>()
    val source = add("s")
    var bytesPerSecond = 1_000_000L
    val errors = ArrayList<Exception>()

    class Got(val at: Long, val source: String, val chapter: String, val page: Int, val listedAt: Long, val arrived: (Long) -> Unit = {}) { /** What was there of it already. */ var from = 0; val what get() = "$chapter/$page" }
    val fetched = ArrayList<Got>()
    /** Pages that were taken out of the app. They need no line, so nothing about them is in [fetched]. */
    val taken = ArrayList<Got>()
    /** Answers instead of the app, if it returns something. */
    var app: suspend (Got) -> Reply? = { null }
    /** Answers instead of the line, if it returns something. */
    var line: suspend (Got) -> Reply? = { null }
    var canShow: (ByteArray) -> Boolean = { true }
    /** Whether the server can send the rest of a page of which some is here. */
    var goesOn = false

    fun shelf(id: String, limits: Limits = Limits(100.0, 2)) = FakeShelf(id, this, limits).also { sources[id] = it }
    fun add(id: String, limits: Limits = Limits(100.0, 2)) = FakeSource(id, this, limits).also { sources[id] = it }

    /** The engine hears every second how much has come in. */
    private suspend fun arrive(size: Int, arrived: (Long) -> Unit) { var n = 0; while (n < size) { val now = minOf((size - n).toLong(), bytesPerSecond).toInt(); delay(now * 1000L / bytesPerSecond); n += now; arrived(n.toLong()) } }

    val fetcher = object : Fetcher {
        override suspend fun get(page: PageRef, begun: Half, arrived: (Long) -> Unit): Reply {
            if (page.url.startsWith("inside|")) {
                val (_, source, chapter, index) = page.url.split("|"); val got = Got(now, source, chapter, index.toInt(), now, arrived); taken += got
                app(got)?.let { return it }
                val p = sources.getValue(source).inside[chapter]?.getOrNull(got.page) ?: return Reply.No(404)
                arrived(p.bytes.size.toLong()); return Reply.Body(p.bytes)
            }
            val (source, chapter, index, at) = page.url.split("|")
            val got = Got(now, source, chapter, index.toInt(), at.toLong(), arrived); fetched += got
            if (begun.count > 0) sources.getValue(source).chapters[chapter]?.getOrNull(got.page)?.let { if (begun.tag == sha256(it.bytes)) got.from = begun.count }
            val odd = line(got)
            val p = sources.getValue(source).chapters[chapter]?.getOrNull(got.page) ?: return odd ?: Reply.No(404)
            val all = p.bytes; val mark = sha256(all); if (begun.tag != mark) begun.start(if (goesOn) all.size.toLong() else -1, if (goesOn) mark else null, isSure = goesOn)
            val from = begun.count
            if (odd is Reply.Line && goesOn) minOf(odd.bytes.toInt(), all.size - from - 1).let { if (it > 0) begun.add(all, it, from) }
            if (odd != null) return odd
            arrive(all.size - from) { n -> begun.add(all, from + n.toInt() - begun.count, begun.count); arrived(n) }
            return Reply.Body(all, fresh = all.size - from)
        }

        override suspend fun piece(file: ArchiveRef, at: Long, count: Int?, tag: String?, arrived: (Long) -> Unit, most: Long, write: (Long, ByteArray, Int) -> Unit): Reply {
            val (source, chapter, _, listed) = file.url.split("|"); val shelf = sources.getValue(source) as FakeShelf
            val got = Got(now, source, chapter, (at / rules.piece).toInt(), listed.toLong(), arrived); fetched += got
            val odd = line(got)
            if (odd is Reply.Line && odd.bytes > 0 && odd.part == null && shelf.ranges && count != null) { // the server had been sending the piece
                val zip = shelf.zip(chapter); val from = at.toInt(); val mark = shelf.mark(); return if (tag != null && tag != mark) Reply.Changed else odd.copy(part = Reply.Piece(zip.copyOfRange(from, minOf(zip.size, from + minOf(odd.bytes.toInt(), count - 1))), zip.size.toLong(), mark))
            }
            if (odd is Reply.Body) return when { // as HttpFetcher has it
                odd.bytes.firstOrNull() == '<'.code.toByte() -> Reply.No(200); at > 0 -> Reply.Changed
                else -> { write(0, odd.bytes, odd.bytes.size); Reply.Whole(odd.bytes.size.toLong(), sha256(odd.bytes)) }
            }
            if (odd != null) return odd
            val zip = shelf.zip(chapter); val mark = shelf.mark()
            if (count == null || !shelf.ranges || tag != null && tag != mark) {
                if (at > 0) return Reply.Changed
                if (zip.size > most) return Reply.TooBig(zip.size.toLong())
                for (i in zip.indices step 700) { val n = minOf(700, zip.size - i); delay(n * 1000L / bytesPerSecond); shelf.sent += n; write(i.toLong(), zip.copyOfRange(i, i + n), n); arrived(i + n.toLong()) }
                return Reply.Whole(zip.size.toLong(), sha256(zip))
            }
            val bytes = zip.copyOfRange(at.toInt(), minOf(zip.size, at.toInt() + count)); shelf.sent += bytes.size; arrive(bytes.size, arrived)
            return Reply.Piece(bytes, zip.size.toLong(), mark)
        }
    }

    val clock = object : Clock { override fun running() = now; override fun wall() = 1_800_000_000_000 + now + clockError; override fun zone(): ZoneId = ZoneOffset.UTC }

    fun engine() = Engine(
        disk, ledger, fetcher, { sources[it] }, net, settings, clock, boot, StandardTestDispatcher(test.testScheduler),
        { canShow(it) }, { TestArchive(disk.read(it)!!) }, rules, Random(3), { if (it !is Killed && it.cause !is Killed) errors += it }, off,
    ).also { last = it }
    var last: Engine? = null

    /** What is wrong with a saved chapter, compared with what the source has. Null if nothing is. */
    fun wrong(e: Engine, label: Label): String? {
        val s = e.chapters.value[label.key] ?: return "no such chapter"
        if (s.state != State.READY) return "${s.state}, ${s.done} of ${s.total}, ${s.why}"
        val truth = sources.getValue(label.source).run { inside[label.chapter] ?: chapters.getValue(label.chapter) }; val pages = e.pages(label.key)
        if (pages.size != truth.size) return "${pages.size} pages instead of ${truth.size}"
        for ((i, p) in pages.withIndex()) if (p.path == null || !disk.read(p.path!!).contentEquals(truth[i].bytes)) return "page $i is not what the source has"
        return if (s.toFix > 0) "pages to fix" else null
    }
}
