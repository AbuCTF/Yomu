package yomu.source

/** For sources that hand out a chapter as one CBZ and cannot give single pages. */
interface ArchiveSource {
    /** The file for [chapter], or null when [PageSource.pages] is the way to get it. */
    suspend fun archive(chapter: ChapterKey): ArchiveRef?
}

/** The same care applies to [url] and [headers] as in [PageRef]. */
data class ArchiveRef(
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val mediaType: String? = null,
    val bytes: Long? = null,
    val pageCount: Int? = null,
) {
    override fun toString(): String = "ArchiveRef($mediaType, bytes=$bytes, pages=$pageCount)"
}
