package yomu.sources.cbz

import java.io.File
import java.io.IOException
import java.io.InputStream
import yomu.source.Problem
import yomu.source.SourceException

/** A folder of pictures, with or without folders for its chapters. */
class ImageFolder private constructor(
    override val pages: List<ComicPage>,
    override val info: ComicInfo?,
    limits: ComicLimits,
) : LocalComic(limits) {
    /** Files on disk are as large as they say, so only the outer limit applies. */
    override val allowance: Long get() = limits.totalBytes

    override fun open(page: ComicPage): InputStream = LimitedStream(File(page.key).inputStream(), limits.pageBytes)

    override fun close() = Unit

    companion object {
        private const val DEEPEST = 8

        fun open(folder: File, limits: ComicLimits = ComicLimits()): ImageFolder {
            if (!folder.isDirectory) throw SourceException(Problem.GONE, "This folder is no longer there")
            val root = folder.canonicalFile
            val files = mutableListOf<Pair<List<String>, File>>()
            collect(root, root, emptyList(), files, limits.files)
            val pages = files.map { (path, file) ->
                page(path, file.path, file.length(), file.inputStream().use { it.head(ImageType.HEAD) })
            }.checked().ifEmpty { throw broken("There are no pictures in this folder") }
            val info = files.filter { (path, file) -> path.last().equals("ComicInfo.xml", ignoreCase = true) && file.length() <= ComicInfo.LARGEST }
                .minByOrNull { it.first.size }
                ?.let { (_, file) -> runCatching { file.readBytes() }.getOrNull()?.let(ComicInfo::parse) }
            return ImageFolder(pages, info, limits)
        }

        private fun collect(root: File, folder: File, path: List<String>, into: MutableList<Pair<List<String>, File>>, most: Int) {
            if (path.size > DEEPEST) throw broken("This folder has too many folders inside each other")
            // Skipping what cannot be read would hide missing pages.
            for (file in folder.listFiles() ?: throw IOException("Could not read the folder ${folder.name}")) {
                val here = path + file.name
                if (isClutter(here)) continue
                val real = file.canonicalFile
                // Copying a link that leads out would put some other file of the user's into the comic.
                if (!real.startsWith(root)) throw broken("This folder has a link to somewhere outside it: ${file.name}")
                // A link back up is a circle.
                if (file.isDirectory && !folder.startsWith(real)) {
                    collect(root, file, here, into, most)
                } else if (file.isFile) {
                    into += here to file
                    if (into.size > most) throw broken("This folder holds more than a comic should")
                }
            }
        }
    }
}
