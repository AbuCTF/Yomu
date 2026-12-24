package yomu.sources.cbz

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import yomu.source.Layout
import yomu.sources.xml.BadXml
import yomu.sources.xml.Node
import yomu.sources.xml.parseXml

/** What ComicInfo.xml, the label most comic tools write into a CBZ, says about the comic. */
data class ComicInfo(
    val title: String? = null,
    val series: String? = null,
    val number: String? = null,
    val volume: String? = null,
    val summary: String? = null,
    val authors: List<String> = emptyList(),
    /** "en", "pt-BR". */
    val language: String? = null,
    /** Only set for manga marked as right to left. Everything else the label can say leaves the direction open. */
    val layout: Layout? = null,
    val web: String? = null,
    val published: Instant? = null,
    val pageCount: Int? = null,
) {
    companion object {
        internal const val LARGEST = 4L * 1024 * 1024

        /** Null when [bytes] is not a readable label. */
        fun parse(bytes: ByteArray): ComicInfo? {
            val root = try {
                parseXml(bytes).takeIf { it.name == "ComicInfo" }
            } catch (_: BadXml) {
                null
            } ?: return null
            return ComicInfo(
                title = root.words("Title"),
                series = root.words("Series"),
                number = root.words("Number"),
                volume = root.words("Volume"),
                summary = root.words("Summary"),
                authors = listOf("Writer", "Penciller", "Inker", "Colorist").flatMap { root.words(it)?.split(',', ';').orEmpty() }
                    .map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
                language = root.words("LanguageISO"),
                layout = Layout.RIGHT_TO_LEFT.takeIf { root.words("Manga").equals("YesAndRightToLeft", ignoreCase = true) },
                web = root.words("Web")?.split(Regex("\\s+"))?.firstOrNull { it.startsWith("https://") || it.startsWith("http://") },
                published = root.date(),
                pageCount = root.words("PageCount")?.toIntOrNull()?.takeIf { it > 0 },
            )
        }

        /** "-1" is how the format writes "not filled in". */
        private fun Node.words(name: String): String? = first(name)?.text?.takeIf { it.isNotEmpty() && it != "-1" }

        private fun Node.date(): Instant? {
            val year = words("Year")?.toIntOrNull() ?: return null
            val month = words("Month")?.toIntOrNull() ?: 1
            val day = words("Day")?.toIntOrNull() ?: 1
            return runCatching { LocalDate.of(year, month, day).atStartOfDay(ZoneOffset.UTC).toInstant() }.getOrNull()
        }
    }
}
