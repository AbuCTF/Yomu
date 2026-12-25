package yomu.sources.shelf

import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import yomu.source.ChapterKey
import yomu.source.ChapterSource
import yomu.source.Limits
import yomu.source.PageRef
import yomu.source.Problem
import yomu.source.SeriesKey
import yomu.source.SourceException
import yomu.sources.net.SourceClient
import yomu.sources.search.KnownTitle

/**
 * The comics that are there from the first start: openly licensed and out of copyright, picked by hand, each with the page
 * that allows it. The list, with covers, is inside the app, so it can be looked through without the internet. Pages come
 * from where the creator or a library keeps them, and a few first chapters are inside the app too.
 *
 * The list grows without a new version of the app: [refresh] gets the newest one from Yomu's own repository.
 *
 * The first look at [items] or [sources] reads the list from the app, some hundredths of a second. Not on the main thread.
 *
 * @param client the app's OkHttpClient, with [inside] as an interceptor
 * @param folder the newest list is kept there. Null keeps it for as long as the app runs
 * @param live sources with a chapter list of their own, that a series of the shelf can point to
 */
class Shelf(
    internal val client: OkHttpClient,
    private val folder: File? = null,
    private val live: List<ChapterSource> = emptyList(),
    private val inside: Inside = Inside(),
    private val addresses: List<HttpUrl> = ADDRESSES,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val clients = addresses.map { SourceClient(client, it, limits = Limits(requestsPerSecond = 4.0, atOnce = 2), maxBytes = 8L shl 20) }
    private val refreshing = Mutex()
    private val reading = ConcurrentHashMap<String, Mutex>()
    private val lists = ConcurrentHashMap<String, SeriesFile>()

    private class Read(val file: ListFile, val places: List<Place>, val entries: Map<SeriesKey, Entry>, val items: List<ShelfItem>, val elsewhere: List<KnownTitle>)

    private val own: Read? by lazy { parse(inside.read(LIST)) }
    private val insidePages: Map<String, Map<String, List<String>>> by lazy { inside.read(INSIDE)?.let { decode(it, INSIDE_TYPE) }.orEmpty() }
    private val latest: MutableStateFlow<Read?> by lazy {
        val saved = parse(kept(LIST))
        // After an update the list in the app can be the newer one.
        MutableStateFlow(listOfNotNull(saved, own).maxByOrNull { it.file.made })
    }
    private val shown by lazy { MutableStateFlow(latest.value?.items.orEmpty()) }
    private val known by lazy { MutableStateFlow(latest.value?.elsewhere.orEmpty()) }

    /** Every series, in the order to show them to somebody new. */
    val items: StateFlow<List<ShelfItem>> by lazy { shown.asStateFlow() }

    /**
     * Well-known titles that are only published elsewhere, for people who look for those first. They have a text and
     * official links, and no picture and no download.
     */
    val elsewhere: StateFlow<List<KnownTitle>> by lazy { known.asStateFlow() }

    /** What the downloader and the search need: one source for each site, and the [live] ones. Always the same ones for as long as the app runs. */
    val sources: List<ChapterSource> by lazy { latest.value?.places.orEmpty().filter { place -> live.none { it.id == place.id } }.map { ShelfSource(this, it) } + live }

    /** Every genre there is, the most common one first. */
    fun genres(): List<String> = items.value.flatMap { it.genres }.groupingBy { it }.eachCount().entries.sortedWith(compareBy({ -it.value }, { it.key })).map { it.key }

    /** Until when the list isn't asked for again. Kept on the phone, so that a restart changes nothing. */
    private var quietUntil: Long? = null

    /**
     * Looks for a newer list, at most twice a day, and returns whether there was one. Call it when somebody opens the
     * shelf. Without a connection nothing happens, what is there stays, and the next look is a little later.
     */
    suspend fun refresh(): Boolean = withContext(Dispatchers.IO) {
        refreshing.withLock {
            val time = now()
            val until = quietUntil ?: kept(ASKED)?.decodeToString()?.trim()?.toLongOrNull() ?: 0
            // Further away than it can be means that the phone's clock was wrong.
            if (until - time in 1..PAUSE) return@withLock false
            var answered = true
            val bytes = try { fetch(LIST) } catch (_: IOException) { answered = false; null } catch (_: SourceException) { null }
            quietUntil = (time + if (answered) PAUSE else SOON).also { keep(ASKED, it.toString().encodeToByteArray()) }
            val found = parse(bytes ?: return@withLock false)
            if (found == null || found.items.isEmpty() || found.file.made <= latest.value?.file?.made.orEmpty()) return@withLock false
            keep(LIST, bytes)
            // The downloader was given the sources when the app started. A new site gets its turn the next time.
            val open = sources.map { it.id }.toSet()
            latest.value = found
            lists.clear()
            shown.value = found.items.filter { it.key.source in open }
            known.value = found.elsewhere
            true
        }
    }

    /** The chapters of one series, from the phone if [Entry.rev] says that those are the newest. */
    internal suspend fun read(item: ShelfItem): SeriesFile = withContext(Dispatchers.IO) {
        val entry = latest.value?.entries?.get(item.key)
        val id = entry?.id ?: item.key.series
        val path = "series/$id.json"
        fun usable(bytes: ByteArray?) = bytes?.let { decode(it, SeriesFile.serializer()) }?.takeIf { it.id == id && it.chapters.isNotEmpty() }
        reading.getOrPut(id, ::Mutex).withLock {
            lists[id]?.let { return@withLock it }
            var older: SeriesFile? = null
            for (find in listOf({ kept(path) }, { inside.read(path) })) {
                val list = usable(find()) ?: continue
                if (list.rev == entry?.rev) return@withLock list.also { lists[id] = it }
                older = older ?: list
            }
            try {
                val bytes = fetch(path)
                val list = usable(bytes) ?: throw SourceException(Problem.BROKEN, "Could not read the chapters")
                keep(path, bytes)
                lists[id] = list
                list
            } catch (e: IOException) {
                older ?: throw e // every chapter in it can still be read
            } catch (e: SourceException) {
                older ?: throw e
            }
        }
    }

    internal fun insidePages(chapter: ChapterKey): List<PageRef>? {
        val lines = insidePages[chapter.series]?.get(chapter.chapter) ?: return null
        val base = inside.address("inside/${chapter.series}/${chapter.chapter}/")
        return lines.mapNotNull { Line(it).page(base, exact = true, headers = emptyMap()) }.takeIf { it.size == lines.size && it.isNotEmpty() }
    }

    private fun parse(bytes: ByteArray?): Read? {
        val file = bytes?.let { decode(it, ListFile.serializer()) }?.takeIf { it.format == FORMAT } ?: return null
        // One by one: a single odd entry must not cost the others.
        val places = file.places.mapNotNull { it.read(Place.serializer()) }.filter { it.id.isNotBlank() && it.name.isNotBlank() }.distinctBy { it.id }
        val open = places.map { it.id } + live.map { it.id }
        val entries = file.series.mapNotNull { it.read(Entry.serializer()) }
            .filter { it.place in open && it.title.isNotBlank() && ID.matches(it.id) }
            .associateBy { SeriesKey(it.place, it.at ?: it.id) }
        val items = entries.mapNotNull { (key, entry) ->
            val cover = entry.cover?.let(::art)
            ShelfItem(
                series = entry.series(key, entry.rights() ?: return@mapNotNull null, cover?.page),
                line = entry.line,
                genres = entry.genres.filter { it.isNotBlank() }.distinct(),
                moods = entry.moods.filter { it in MOODS }.distinct().take(2),
                cover = cover,
                scene = entry.scene?.let(::art),
                chapterBytes = entry.chapters?.takeIf { it > 0 }?.let { count -> entry.bytes?.div(count) },
                changed = entry.changedOn,
                inside = insidePages[entry.id]?.size ?: 0,
                mature = entry.mature,
                mayCrop = entry.mayCrop,
            )
        }
        return Read(file, places, entries, items, file.elsewhere.mapNotNull { it.read(Elsewhere.serializer())?.known() }.distinctBy { it.id })
    }

    /** From inside the app if it is there, otherwise from where the newest list comes from, or from the comic's site. */
    private fun art(art: Art): Picture? {
        val file = art.file?.takeIf(Inside::isPlain)
        val address = when {
            file == null -> web(art.url)
            inside.has(file) -> inside.address(file).toString()
            else -> addresses.firstOrNull()?.newBuilder()?.addPathSegments(file)?.build()?.toString()
        }
        return address?.let(art::at)
    }

    /** The first address that answers. Some networks block one of them. If none has it, what a server said counts more than a line that was cut. */
    private suspend fun fetch(path: String): ByteArray {
        var trouble: Exception? = null
        for ((client, address) in clients zip addresses) {
            try {
                return client.send(address.newBuilder().addPathSegments(path).build()).body
            } catch (e: IOException) { trouble = trouble ?: e } catch (e: SourceException) { trouble = trouble as? SourceException ?: e }
        }
        throw trouble ?: IOException("There is no address for the list")
    }

    private fun <T> decode(bytes: ByteArray, type: KSerializer<T>): T? = runCatching { SourceClient.lenient.decodeFromString(type, bytes.decodeToString()) }.getOrNull()

    private fun kept(path: String): ByteArray? = folder?.let { File(it, path) }?.takeIf { it.isFile }?.let { runCatching { it.readBytes() }.getOrNull() }

    /** All of it or nothing. If there is no room, it is fetched again the next time. */
    private fun keep(path: String, bytes: ByteArray) {
        val file = File(folder ?: return, path)
        val part = File(file.path + ".part")
        try {
            file.parentFile?.mkdirs()
            part.writeBytes(bytes)
            if (!part.renameTo(file)) part.delete()
        } catch (_: IOException) {
            part.delete()
        }
    }

    companion object {
        /** A branch of Yomu's repository that a job on GitHub keeps up to date, and a second way to the same files. */
        val ADDRESSES = listOf("https://raw.githubusercontent.com/AbuCTF/Yomu/shelf/", "https://cdn.jsdelivr.net/gh/AbuCTF/Yomu@shelf/").map { it.toHttpUrl() }
        private const val LIST = "list.json"
        private const val INSIDE = "inside.json"
        private const val ASKED = "asked"
        private val MOODS = setOf("Funny", "Quiet", "Dark", "Far away")
        private const val PAUSE = 12L * 3600 * 1000

        /** After a look that reached nobody. */
        private const val SOON = 15L * 60 * 1000

        /** It becomes a file name. */
        private val ID = Regex("[a-z0-9][a-z0-9-]{0,60}")
        private val INSIDE_TYPE = MapSerializer(String.serializer(), MapSerializer(String.serializer(), ListSerializer(String.serializer())))
    }
}
