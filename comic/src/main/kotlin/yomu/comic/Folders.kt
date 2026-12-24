package yomu.comic

/** A folder as it came, before anyone knows what it is. [ref] is whatever the app needs to open it again. */
data class Folder<T>(
    val name: String,
    val ref: T,
    val folders: List<Folder<T>>,
    val files: List<Item<T>>,
    /** How many of the files are pictures. A shelf can have 100,000 of them, so [files] may hold only the first one. */
    val pictures: Int = files.count { isImageFile(it.name) },
)

data class Item<T>(val name: String, val ref: T)

/** [cover] is a picture that lies next to the chapters. */
data class FoundSeries<T>(val title: String, val chapters: List<FoundChapter<T>>, val cover: T? = null)

data class FoundChapter<T>(
    val name: ChapterName,
    val fileName: String,
    val ref: T,
    /** A folder of pictures, not a CBZ. */
    val isFolder: Boolean,
)

/**
 * Makes series out of a folder that someone picked. It can be one chapter, one series, or a shelf of them:
 *
 *     pictures                       one chapter
 *     Ch 1.cbz, Ch 2.cbz             one series
 *     Ch 1/pictures, Ch 2/pictures   one series
 *     Series/Ch 1.cbz, …             a shelf
 *     Series/Volume 1/Ch 1.cbz, …    a shelf, with volumes
 */
fun <T> findSeries(root: Folder<T>): List<FoundSeries<T>> {
    val found = LinkedHashMap<String, Pair<String, MutableList<FoundChapter<T>>>>()
    val covers = HashMap<String, T>()

    fun add(title: String, chapter: FoundChapter<T>) {
        found.getOrPut(seriesKey(title)) { title to ArrayList() }.second += chapter
    }

    /** [above] is the next folder further up that has a name of its own, and [volume] what the folders between say. */
    fun visit(folder: Folder<T>, parent: Folder<T>?, above: String?, volume: String?) {
        val own = readChapterName(folder.name)
        // Not for a bare number, that can be the name of a series.
        val isVolume = above != null && own.volume != null && own.series == null
        val series = if (isVolume) above else folder.name
        val volumeHere = if (isVolume) own.volume else null

        val comics = folder.files.filter { isComicFile(it.name) }.map { it to readChapterName(it.name) }
        // In a folder with a name of its own, the folder is the series. Loose files on a shelf name their own.
        val names = comics.mapNotNull { (_, name) -> name.ownSeries?.let(::seriesKey) }.distinct()
        val ownNames = parent == null && (folder.folders.isNotEmpty() || names.size > 1)
        for ((comic, name) in comics) {
            val title = if (!ownNames) series else name.ownSeries ?: if (name.number != null || name.volume != null) series else name.title ?: series
            add(readSeriesName(title), FoundChapter(name.copy(volume = name.volume ?: volumeHere), comic.name, comic.ref, isFolder = false))
        }

        // One picture next to the chapters is a cover, not a chapter.
        val coverOnly = folder.pictures <= 2 && (comics.isNotEmpty() || folder.folders.isNotEmpty())
        val first = folder.files.firstOrNull { isImageFile(it.name) }
        if (first != null && coverOnly) seriesKey(readSeriesName(series)).let { if (series == folder.name || it !in covers) covers[it] = first.ref }
        if (first != null && !coverOnly) {
            val isChapter = own.number != null || own.volume != null
            val title = if (parent != null && above != null && (isChapter || parent.folders.size > 1)) above else own.series ?: folder.name
            add(readSeriesName(title), FoundChapter(own.copy(volume = own.volume ?: volume), folder.name, folder.ref, isFolder = true))
        }
        folder.folders.sortedWith { a, b -> NaturalOrder.compare(a.name, b.name) }.forEach { visit(it, folder, series, volumeHere) }
    }

    visit(root, null, null, null)
    return found.map { (key, it) -> FoundSeries(it.first, inOrder(it.second), covers[key]) }
}

private val ChapterName.ownSeries: String? get() = series.takeIf { !byGroup }

/** Files that were picked one by one. Their names are all there is to go by. */
fun <T> findSeries(files: List<Item<T>>): List<FoundSeries<T>> {
    val found = LinkedHashMap<String, Pair<String, MutableList<FoundChapter<T>>>>()
    for (file in files.filter { isComicFile(it.name) }) {
        val name = readChapterName(file.name)
        val title = name.series ?: name.title ?: file.name.withoutComicEnding()
        found.getOrPut(seriesKey(title)) { title to ArrayList() }.second += FoundChapter(name, file.name, file.ref, isFolder = false)
    }
    return found.values.map { (title, chapters) -> FoundSeries(title, inOrder(chapters)) }
}

/**
 * By number where each chapter has its own, otherwise by volume and name.
 *
 * Chapters without a volume are usually the newest, which are in none yet, so they come last. But next to a "Season 2"
 * that starts at 1 again, they are the first season.
 */
fun <T> inOrder(chapters: List<FoundChapter<T>>): List<FoundChapter<T>> {
    val byName = Comparator<FoundChapter<T>> { a, b -> NaturalOrder.compare(a.fileName, b.fileName) }
    val numbers = chapters.mapNotNull { it.name.number }
    val eachItsOwn = numbers.size == chapters.size && numbers.distinct().size == numbers.size
    if (eachItsOwn) return chapters.sortedWith(compareBy(NumberOrder) { it.name.number })

    val (loose, inVolumes) = chapters.partition { it.name.volume == null }
    val again = inVolumes.mapNotNullTo(HashSet()) { it.name.number }
    val lowest = inVolumes.map { it.name.volume }.minWithOrNull(NumberOrder)
    val start = inVolumes.filter { it.name.volume == lowest }.mapNotNull { it.name.number }.minWithOrNull(NumberOrder)
    val first = loose.mapNotNull { it.name.number }.minWithOrNull(NumberOrder)
    val startsOver = start != null && (NumberOrder.compare(start, "1") <= 0 || NumberOrder.compare(first, start) <= 0)
    val isFirstSeason = lowest != null && NumberOrder.compare(lowest, "1") > 0 && startsOver && loose.any { it.name.number in again }
    val order = compareBy<FoundChapter<T>, String?>(NumberOrder) { it.name.volume }.thenBy(NumberOrder) { it.name.number }.then(byName)
    return if (isFirstSeason) loose.sortedWith(order) + inVolumes.sortedWith(order) else chapters.sortedWith(order)
}
